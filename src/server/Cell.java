package server;

import common.CsvStore;
import common.Microservice;
import common.Protocol;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Celula base de la arquitectura ADS. Arranca SIN servicios: su funcionalidad (genes
 * activos) son microservicios que carga desde disco en tiempo de ejecucion
 * (ver {@link ServiceRegistry}), por orden del Gestor de Servicios (SVC_CMD) o por
 * argumentos de arranque. El programa base no contiene la logica de ninguna operacion.
 *
 * Conserva todos los mecanismos del segundo y primer tramo del tercer parcial:
 * seleccion distribuida con failover por PRESENCE, ACK por folio, huella y reconexion
 * automatica. La seleccion se hace POR SERVICIO: una celula puede tener varios activos.
 *
 * AUTORRECUPERACION (sin controlador central). Cada celula conoce por PRESENCE cuantas
 * celulas viven con cada servicio que ella tiene activo. Recuerda el nivel maximo
 * alcanzado (acotado por "replicas requeridas"). Si el numero de vivas cae por debajo,
 * las celulas supervivientes calculan, por su cuenta, un orden determinista; la de rango 0
 * clona de inmediato y las demas esperan un retardo escalonado y re-evaluan antes de actuar.
 * El clon es un proceso Java nuevo que carga el microservicio desde disco.
 *
 * FRENOS CONTRA LA CLONACION ILIMITADA ("cancer"):
 *   1. Meta acotada: solo se clona si vivas + clones en gestacion &lt; nivel de referencia,
 *      y el nivel nunca supera las replicas requeridas.
 *   2. Clones en gestacion: un clon lanzado cuenta (aviso CLONE) hasta que aparece su
 *      PRESENCE o vence una gracia.
 *   3. Enfriamiento: tras clonar un servicio, esa celula espera antes de clonarlo de nuevo.
 *   4. Topes duros: maximo de clones por celula y generacion maxima (un clon de un clon
 *      puede existir; uno de tercer nivel no).
 *   5. Parada: al alcanzar el nivel la condicion deja de cumplirse.
 *   6. Exceso: si hay mas vivas que las requeridas de forma sostenida, el clon mas reciente
 *      se apaga solo.
 * Una baja voluntaria (REMOVE) avisa con SVC_LEAVE y rebaja el nivel: no se trata como falla.
 *
 * Uso:
 *   java [-Dads.replicas=4] [-Dads.heal=false] server.Cell &lt;celulaId&gt; [host] [puerto] [SERVICIO[:version]]...
 */
public class Cell {

    private static final long PRESENCE_PERIOD_MS = 2_000L;
    private static final long PRESENCE_EXPIRY_MS = 6_000L;
    private static final long FAILOVER_STEP_MS = 500L;
    private static final long RECONNECT_DELAY_MS = 1_500L;

    // --- Autorrecuperacion ---
    private static final long HEAL_PERIOD_MS = 2_000L;
    /** Retardo escalonado por posicion (rango) antes de que una celula clone. */
    private static final long CLONE_STEP_MS = 4_000L;
    /** Tiempo que un clon lanzado cuenta como "en gestacion". */
    private static final long CLONE_GRACE_MS = 10_000L;
    /** Enfriamiento entre dos clonaciones del mismo servicio por la misma celula. */
    private static final long CLONE_COOLDOWN_MS = 15_000L;
    /** Exceso sostenido tras el cual el clon mas reciente se apaga. */
    private static final long EXCESS_MS = 20_000L;
    /** Tras (re)conectar, se espera a que PRESENCE refresque la vista antes de evaluar fallas. */
    private static final long HEAL_WARMUP_MS = 10_000L;
    private static final int MAX_CLONES_PER_CELL = 3;
    private static final int MAX_GENERATION = 2;

    /** Ultima PRESENCE vista de una celula para un servicio, y su generacion. */
    private static final class Seen {
        final long ts;
        final int gen;

        Seen(long ts, int gen) {
            this.ts = ts;
            this.gen = gen;
        }
    }

    private final String cellId;
    private final String host;
    private final int port;
    private final ServiceRegistry registry;
    private final CsvStore store;

    private volatile String myNode = "?";
    private volatile PrintWriter out;

    /** servicio -> (celula -> ultima PRESENCE en ms). Solo servicios que esta celula tiene activos. */
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Seen>> live = new ConcurrentHashMap<>();

    /** Generacion de esta celula: 0 = original, 1 = clon, 2 = clon de un clon. */
    private final int gen = Integer.getInteger("ads.gen", 0);
    /** Replicas requeridas por servicio (nivel maximo de disponibilidad a restaurar). */
    private final int required = Math.max(1, Integer.getInteger("ads.replicas", 4));
    /** -Dads.heal=false desactiva la autorrecuperacion (util para demostrar solo la tolerancia a ACK). */
    private final boolean healEnabled = !"false".equalsIgnoreCase(System.getProperty("ads.heal", "true"));
    private final ConcurrentHashMap<String, Integer> peak = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> deficitSince = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> lastClone = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> excessSince = new ConcurrentHashMap<>();
    /** Clones en gestacion: idHijo -> {servicio, instante}. */
    private final ConcurrentHashMap<String, Object[]> pending = new ConcurrentHashMap<>();
    private volatile int clonesMade = 0;
    /** Instante en que se establecio la conexion actual con el nodo (0 = desconectada). */
    private volatile long connectedSince = 0;
    private final ConcurrentHashMap<String, Long> answered = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> handledHere = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> commandsSeen = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);

    public Cell(String cellId, String host, int port, ServiceRegistry registry) {
        this.cellId = cellId;
        this.host = host;
        this.port = port;
        this.registry = registry;
        this.store = new CsvStore("servidor_" + cellId + "_resultados.csv",
                "timestamp,evento,msgId,folio,servicio,serverId,nodo,huella,expresion,resultado");
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.out.println("Uso: java server.Cell <celulaId> [host] [puerto] [SERVICIO[:version]]...");
            return;
        }
        String host = args.length >= 2 ? args[1] : "localhost";
        int port = 6001;
        if (args.length >= 3) {
            try {
                port = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                System.err.println("Puerto invalido, usando 6001.");
            }
        }
        List<String> initial = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            initial.add(args[i]);
        }
        new Cell(args[0], host, port, ServiceRegistry.defaultRegistry()).start(initial);
    }

    public void start(List<String> initialServices) {
        System.out.println("=== CELULA " + cellId + " (programa base, sin logica de operaciones) ===");
        System.out.println("Carpeta de microservicios: " + registry.dir().toAbsolutePath());
        System.out.println("Persistencia en: " + store.path());

        for (String spec : initialServices) {
            String[] p = spec.split(":", 2);
            ServiceRegistry.Result r = registry.install(p[0].toUpperCase(), p.length > 1 ? p[1] : "");
            logService("INSTALL", p[0].toUpperCase(), r);
        }
        if (registry.activeVersions().isEmpty()) {
            System.out.println("Servicios activos: ninguno (esperando ordenes del Gestor de Servicios).");
        }

        scheduler.scheduleAtFixedRate(this::presenceTick, 0, PRESENCE_PERIOD_MS, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(this::cleanupTick, 30, 30, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(this::safeHealTick, 5_000, HEAL_PERIOD_MS, TimeUnit.MILLISECONDS);
        System.out.println("Generacion " + gen + (gen > 0 ? " (clon)" : " (original)")
                + "; replicas requeridas por servicio: " + required
                + (healEnabled ? "" : "; AUTORRECUPERACION DESACTIVADA (ads.heal=false)"));
        connectLoop();
    }

    // -----------------------------------------------------------------------
    // Conexion con reconexion automatica
    // -----------------------------------------------------------------------

    private void connectLoop() {
        while (true) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 3000);
                socket.setTcpNoDelay(true);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter w = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                this.out = w;
                this.connectedSince = System.currentTimeMillis();

                // HELLO como SERVER; el campo svc lista los servicios activos al conectar.
                w.println(Protocol.hello(Protocol.ROLE_SERVER, cellId,
                        String.join(",", registry.activeVersions().keySet())));
                System.out.println("Conectada al nodo " + host + ":" + port + " como CELULA.");
                System.out.println("Esperando mensajes por broadcast...");

                String line;
                while ((line = in.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty()) {
                        handleLine(line);
                    }
                }
                System.err.println("Conexion con el nodo cerrada. Reintentando...");
            } catch (IOException e) {
                System.err.println("Celula " + cellId + " sin conexion (" + e.getMessage()
                        + "). Reintentando en " + (RECONNECT_DELAY_MS / 1000.0) + "s...");
            }
            this.out = null;
            this.connectedSince = 0;
            sleep(RECONNECT_DELAY_MS);
        }
    }

    // -----------------------------------------------------------------------
    // Mensajes entrantes
    // -----------------------------------------------------------------------

    private void handleLine(String line) {
        Map<String, String> f = Protocol.parse(line);
        switch (Protocol.typeOf(f)) {
            case Protocol.WELCOME:
                myNode = f.getOrDefault("node", "?");
                System.out.println("Asociada al nodo " + myNode + " del Campo de Datos.");
                break;

            case Protocol.PRESENCE: {
                String svc = f.getOrDefault("svc", "");
                String other = f.getOrDefault("origin", "");
                // Solo importan los servidores de servicios que yo tengo activos.
                if (!other.isEmpty() && registry.activeVersions().containsKey(svc)) {
                    live.computeIfAbsent(svc, k -> new ConcurrentHashMap<>())
                            .put(other, new Seen(System.currentTimeMillis(), parseInt(f.get("gen"))));
                    pending.remove(other); // el clon ya aparecio: deja de estar en gestacion
                }
                break;
            }

            case Protocol.CLONE: {
                // Otra celula lanzo un clon: cuenta como "en gestacion" para todos.
                String child = f.getOrDefault("child", "");
                if (!child.isEmpty() && !cellId.equals(f.getOrDefault("by", ""))) {
                    pending.putIfAbsent(child, new Object[]{f.getOrDefault("svc", ""), System.currentTimeMillis()});
                }
                break;
            }

            case Protocol.SVC_LEAVE: {
                // Baja voluntaria: no es una falla, se rebaja el nivel de referencia.
                String svc = f.getOrDefault("svc", "");
                ConcurrentHashMap<String, Seen> m = live.get(svc);
                if (m != null) {
                    m.remove(f.getOrDefault("cell", ""));
                    peak.computeIfPresent(svc, (k, v) -> Math.min(v, aliveSorted(svc).size()));
                }
                break;
            }

            case Protocol.OP_RES:
                answered.put(f.getOrDefault("folio", ""), System.currentTimeMillis());
                break;

            case Protocol.OP_REQ:
                handleRequest(f);
                break;

            case Protocol.SVC_CMD:
                handleCommand(f);
                break;

            default:
                break;
        }
    }

    // -----------------------------------------------------------------------
    // Ordenes del Gestor de Servicios
    // -----------------------------------------------------------------------

    private void handleCommand(Map<String, String> f) {
        String target = f.getOrDefault("target", "");
        if (!cellId.equals(target)) {
            return; // orden para otra celula
        }
        String cmdId = f.getOrDefault("msgId", "");
        if (commandsSeen.putIfAbsent(cmdId, System.currentTimeMillis()) != null) {
            return; // orden repetida
        }
        String action = f.getOrDefault("action", "");
        String svc = f.getOrDefault("svc", "").toUpperCase();
        String ver = f.getOrDefault("version", "");

        if (Protocol.ACT_KILL.equals(action)) {
            // Falla simulada: termina de golpe, sin avisar ni descargar nada.
            System.out.println("[" + cellId + "] KILL recibido: simulando falla abrupta.");
            store.append(CsvStore.now(), "KILL", Protocol.newMsgId(), "", "", cellId, myNode, "", "", "falla simulada");
            send(Protocol.svcResult(cmdId, cellId, action, svc, "", true, "falla simulada", Protocol.DEFAULT_TTL));
            sleep(200);
            Runtime.getRuntime().halt(1);
            return;
        }

        ServiceRegistry.Result r;
        switch (action) {
            case Protocol.ACT_INSTALL: r = registry.install(svc, ver); break;
            case Protocol.ACT_REMOVE:  r = registry.remove(svc); break;
            case Protocol.ACT_UPDATE:  r = registry.update(svc, ver); break;
            default: r = new ServiceRegistry.Result(false, "accion desconocida: " + action);
        }
        logService(action, svc, r);
        if (r.ok && Protocol.ACT_REMOVE.equals(action)) {
            // Baja voluntaria: avisar para que los demas no la traten como falla.
            send(Protocol.svcLeave(cellId, svc, Protocol.DEFAULT_TTL));
            peak.remove(svc);
            deficitSince.remove(svc);
            live.remove(svc);
        }

        Map<String, String> now = registry.activeVersions();
        send(Protocol.svcResult(cmdId, cellId, action, svc, now.getOrDefault(svc, ""),
                r.ok, r.detail, Protocol.DEFAULT_TTL));
        presenceTick(); // anunciar de inmediato el nuevo conjunto de servicios activos
    }

    private void logService(String action, String svc, ServiceRegistry.Result r) {
        System.out.println("[" + cellId + "] " + action + " " + svc + ": "
                + (r.ok ? "OK - " : "ERROR - ") + r.detail);
        store.append(CsvStore.now(), r.ok ? "SERVICIO-" + action : "SERVICIO-" + action + "-ERROR",
                Protocol.newMsgId(), "", svc, cellId, myNode, "", "", r.detail);
    }

    // -----------------------------------------------------------------------
    // Solicitudes: seleccion distribuida + failover (por servicio)
    // -----------------------------------------------------------------------

    private void handleRequest(Map<String, String> f) {
        final String cc = f.getOrDefault("cc", "");
        Microservice ms = registry.byContentCode(cc);
        if (ms == null) {
            return; // no tengo ese gen activo: ignoro el Codigo de Contenido
        }
        final String service = ms.serviceName();
        final String folio = f.getOrDefault("folio", f.getOrDefault("msgId", ""));
        if (folio.isEmpty()) {
            return;
        }

        sendAck(f, folio, service);
        if (handledHere.containsKey(folio)) {
            return;
        }

        List<String> alive = aliveSorted(service);
        int n = alive.size();
        int myIndex = alive.indexOf(cellId);
        if (myIndex < 0) {
            myIndex = n;
            n = n + 1;
        }
        int primary = Math.floorMod(folio.hashCode(), Math.max(1, n));
        final int rank = Math.floorMod(myIndex - primary, Math.max(1, n));
        long delay = rank * FAILOVER_STEP_MS;

        if (delay == 0) {
            respond(f, folio, "PRIMARIO");
        } else {
            scheduler.schedule(() -> {
                if (answered.containsKey(folio) || handledHere.containsKey(folio)) {
                    return;
                }
                respond(f, folio, "FAILOVER(rank=" + rank + ")");
            }, delay, TimeUnit.MILLISECONDS);
        }
    }

    private List<String> aliveSorted(String service) {
        long cutoff = System.currentTimeMillis() - PRESENCE_EXPIRY_MS;
        List<String> list = new ArrayList<>();
        ConcurrentHashMap<String, Seen> m = live.get(service);
        if (m != null) {
            for (Map.Entry<String, Seen> e : m.entrySet()) {
                if (e.getValue().ts >= cutoff && !e.getKey().equals(cellId)) {
                    list.add(e.getKey());
                }
            }
        }
        list.add(cellId); // esta celula siempre se cuenta como viva
        Collections.sort(list);
        return list;
    }

    private void respond(Map<String, String> f, String folio, String rolInfo) {
        String cc = f.getOrDefault("cc", "");
        Microservice ms = registry.byContentCode(cc); // puede haberse dado de baja en el intervalo
        if (ms == null) {
            return;
        }
        if (handledHere.putIfAbsent(folio, System.currentTimeMillis()) != null) {
            return;
        }
        answered.put(folio, System.currentTimeMillis());

        String originGui = f.getOrDefault("origin", "");
        String a = f.getOrDefault("a", "");
        String b = f.getOrDefault("b", "");
        String expression = a + " " + ms.symbol() + " " + b;
        String resultText = ms.execute(a, b);

        System.out.println("[" + cellId + "] Atendiendo " + cc + " folio=" + folio + " (" + rolInfo
                + ") con " + ms.serviceName() + " v" + ms.version() + " (GUI " + originGui + "): "
                + expression + " = " + resultText);

        String huella = huellaOf(f);
        store.append(CsvStore.now(), "RESPONDE(" + rolInfo + ")", Protocol.newMsgId(), folio,
                ms.serviceName() + " v" + ms.version(), cellId, myNode, huella, expression, resultText);

        send(Protocol.opResponse(Protocol.newMsgId(), folio, Protocol.resCodeForReqCode(cc), cellId,
                originGui, expression, resultText, huella, Protocol.DEFAULT_TTL));
    }

    private static String huellaOf(Map<String, String> f) {
        return f.getOrDefault("origin", "") + "@" + f.getOrDefault("trail", "");
    }

    private void sendAck(Map<String, String> f, String folio, String service) {
        String ackId = Protocol.newMsgId();
        String huella = huellaOf(f);
        boolean sent = send(Protocol.ack(ackId, folio, cellId, service,
                f.getOrDefault("origin", ""), huella, Protocol.DEFAULT_TTL));
        System.out.println("[" + cellId + "] ACK folio=" + folio + " huella=" + huella
                + (sent ? "" : " (sin conexion, no enviado)"));
        store.append(CsvStore.now(), "ACK", ackId, folio, service, cellId, myNode, huella, "", "");
    }

    // -----------------------------------------------------------------------
    // Presencia y limpieza
    // -----------------------------------------------------------------------

    private void presenceTick() {
        long now = System.currentTimeMillis();
        Map<String, String> active = registry.activeVersions();
        // Un PRESENCE por servicio activo (mismo formato que antes: la GUI no cambia).
        for (Map.Entry<String, String> e : active.entrySet()) {
            live.computeIfAbsent(e.getKey(), k -> new ConcurrentHashMap<>()).put(cellId, new Seen(now, gen));
            send(Protocol.presence(cellId, e.getKey(), e.getValue(), gen, Protocol.DEFAULT_TTL));
        }
        // Topologia: la celula se anuncia aunque no tenga servicios activos.
        StringBuilder sv = new StringBuilder();
        for (Map.Entry<String, String> e : active.entrySet()) {
            sv.append(sv.length() > 0 ? "," : "").append(e.getKey()).append(':').append(e.getValue());
        }
        send(Protocol.topo(cellId, Protocol.ROLE_SERVER, myNode, sv.toString(), gen, Protocol.DEFAULT_TTL));
        // Olvidar servicios dados de baja y servidores expirados.
        live.keySet().removeIf(svc -> !active.containsKey(svc));
        long cutoff = now - PRESENCE_EXPIRY_MS;
        for (ConcurrentHashMap<String, Seen> m : live.values()) {
            m.entrySet().removeIf(e -> !e.getKey().equals(cellId) && e.getValue().ts < cutoff);
        }
    }

    // -----------------------------------------------------------------------
    // Autorrecuperacion
    // -----------------------------------------------------------------------

    private void safeHealTick() {
        try {
            healTick();
        } catch (RuntimeException e) {
            System.err.println("[" + cellId + "] error en autorrecuperacion: " + e);
        }
    }

    private void healTick() {
        if (!healEnabled) {
            return;
        }
        long now = System.currentTimeMillis();
        pending.entrySet().removeIf(e -> now - (Long) e.getValue()[1] > CLONE_GRACE_MS);

        // Una celula aislada (sin nodo) no puede distinguir "los demas cayeron" de "yo estoy
        // desconectada": no clona. Una falla local no debe disparar clonacion.
        long since = connectedSince;
        if (since == 0 || now - since < HEAL_WARMUP_MS) {
            deficitSince.clear();
            return;
        }

        for (Map.Entry<String, String> sv : registry.activeVersions().entrySet()) {
            String svc = sv.getKey();
            List<String> alive = aliveSorted(svc);
            int n = alive.size();
            int pend = 0;
            for (Object[] p : pending.values()) {
                if (svc.equals(p[0])) {
                    pend++;
                }
            }
            // Nivel de referencia: el mayor observado, sin pasar de las replicas requeridas.
            int ref = peak.merge(svc, Math.min(required, n), Math::max);

            // --- Exceso (solo lo aplican los clones) ---
            if (n > required) {
                excessSince.putIfAbsent(svc, now);
                if (gen > 0 && now - excessSince.get(svc) >= EXCESS_MS && isNewestClone(svc)) {
                    System.out.println("[" + cellId + "] EXCESO sostenido de " + svc + " (" + n + " > "
                            + required + "): este clon se apaga.");
                    store.append(CsvStore.now(), "EXCESO-SALE", Protocol.newMsgId(), "", svc, cellId,
                            myNode, "", "vivas=" + n, "requeridas=" + required);
                    send(Protocol.svcLeave(cellId, svc, Protocol.DEFAULT_TTL));
                    sleep(200);
                    System.exit(0);
                }
            } else {
                excessSince.remove(svc);
            }

            // --- Deficit ---
            int deficit = ref - n - pend;
            if (deficit <= 0) {
                if (deficitSince.remove(svc) != null) {
                    System.out.println("[" + cellId + "] " + svc + ": nivel cubierto (vivas=" + n
                            + ", en gestacion=" + pend + ", nivel=" + ref + "). Clonacion detenida.");
                    store.append(CsvStore.now(), "CLONACION-DETENIDA", Protocol.newMsgId(), "", svc,
                            cellId, myNode, "", "vivas=" + n, "nivel=" + ref);
                }
                continue;
            }
            Long first = deficitSince.putIfAbsent(svc, now);
            if (first == null) {
                first = now;
                System.out.println("[" + cellId + "] " + svc + ": FALLA detectada, vivas=" + n + " < nivel="
                        + ref + " (en gestacion=" + pend + ")");
                store.append(CsvStore.now(), "FALLA-DETECTADA", Protocol.newMsgId(), "", svc, cellId,
                        myNode, "", "vivas=" + n, "nivel=" + ref);
            }

            // Orden determinista entre las supervivientes (mismo calculo en todas).
            int myIndex = alive.indexOf(cellId);
            int rank = Math.floorMod(myIndex - Math.floorMod(svc.hashCode(), Math.max(1, n)), Math.max(1, n));
            if (now - first < rank * CLONE_STEP_MS) {
                continue; // no es mi turno todavia; re-evaluare en el siguiente ciclo
            }
            if (gen >= MAX_GENERATION) {
                continue; // freno: generacion maxima
            }
            if (clonesMade >= MAX_CLONES_PER_CELL) {
                continue; // freno: tope de clones por celula
            }
            if (now - lastClone.getOrDefault(svc, 0L) < CLONE_COOLDOWN_MS) {
                continue; // freno: enfriamiento
            }
            spawnClone(svc, sv.getValue(), n, ref);
        }
    }

    /** True si esta celula es la candidata a apagarse: mayor generacion y, a igualdad, mayor id. */
    private boolean isNewestClone(String svc) {
        ConcurrentHashMap<String, Seen> m = live.get(svc);
        if (m == null) {
            return false;
        }
        String best = cellId;
        int bestGen = gen;
        long cutoff = System.currentTimeMillis() - PRESENCE_EXPIRY_MS;
        for (Map.Entry<String, Seen> e : m.entrySet()) {
            if (e.getValue().ts < cutoff) {
                continue;
            }
            int g = e.getValue().gen;
            if (g > bestGen || (g == bestGen && e.getKey().compareTo(best) > 0)) {
                best = e.getKey();
                bestGen = g;
            }
        }
        return best.equals(cellId);
    }

    /** Lanza un proceso Java nuevo (clon) que carga el microservicio desde disco. */
    private void spawnClone(String svc, String version, int alive, int ref) {
        String child = cellId + "-c" + Protocol.newSession();
        try {
            File logs = new File("logs");
            logs.mkdirs();
            String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
            ProcessBuilder pb = new ProcessBuilder(java,
                    "-Dads.gen=" + (gen + 1),
                    "-Dads.replicas=" + required,
                    "-Dads.servicios=" + registry.dir().toAbsolutePath(),
                    "-cp", System.getProperty("java.class.path"),
                    "server.Cell", child, host, Integer.toString(port), svc + ":" + version);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File(logs, child + ".log"));
            Process proc = pb.start();
            clonesMade++;
            lastClone.put(svc, System.currentTimeMillis());
            pending.put(child, new Object[]{svc, System.currentTimeMillis()});
            send(Protocol.clone(cellId, child, svc, Protocol.DEFAULT_TTL));
            System.out.println("[" + cellId + "] CLONANDO " + svc + ": nuevo clon " + child + " (gen "
                    + (gen + 1) + ", pid " + proc.pid() + "); vivas=" + alive + " nivel=" + ref
                    + "; clones hechos por esta celula: " + clonesMade + "/" + MAX_CLONES_PER_CELL);
            store.append(CsvStore.now(), "CLONAR", Protocol.newMsgId(), "", svc, cellId, myNode, "",
                    "hijo=" + child, "vivas=" + alive + ";nivel=" + ref + ";gen=" + (gen + 1));
            // Registrar el pid para que detener.sh tambien cierre los clones.
            if (Files.exists(Paths.get(".pids"))) {
                Files.write(Paths.get(".pids"), (proc.pid() + System.lineSeparator()).getBytes(),
                        StandardOpenOption.APPEND);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[" + cellId + "] no se pudo clonar " + svc + ": " + e);
        }
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void cleanupTick() {
        long cutoff = System.currentTimeMillis() - 120_000L;
        answered.entrySet().removeIf(e -> e.getValue() < cutoff);
        handledHere.entrySet().removeIf(e -> e.getValue() < cutoff);
        commandsSeen.entrySet().removeIf(e -> e.getValue() < cutoff);
    }

    private boolean send(String message) {
        PrintWriter w = this.out;
        if (w == null) {
            return false;
        }
        synchronized (this) {
            w.println(message);
            return !w.checkError();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
