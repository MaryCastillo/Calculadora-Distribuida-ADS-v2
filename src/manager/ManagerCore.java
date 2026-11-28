package manager;

import common.Launcher;
import common.Protocol;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Logica del Gestor de Servicios (sin interfaz grafica).
 *
 * Se conecta a un nodo como una celula mas (rol MANAGER) y construye la TOPOLOGIA con los
 * anuncios que circulan por broadcast: TOPO (celulas y sus servicios activos) y NODE (nodos
 * disponibles). Las entradas expiran si dejan de anunciarse, asi que la topologia refleja
 * altas, bajas y fallas. Desde aqui se envian las ordenes SVC_CMD (alta, baja, modificacion).
 *
 * Es una herramienta de administracion: el sistema no depende de ella. Si se cierra, las
 * celulas, los nodos y la autorrecuperacion siguen funcionando.
 */
public class ManagerCore {

    private static final long EXPIRY_MS = 6_000L;
    private static final long RECONNECT_DELAY_MS = 1_500L;

    /** Celula tal como la ve el gestor. */
    public static final class CellInfo {
        public final String id;
        public final String role;
        public final String node;
        public final Map<String, String> services; // servicio -> version
        public final int gen;
        final long ts;

        CellInfo(String id, String role, String node, Map<String, String> services, int gen, long ts) {
            this.id = id;
            this.role = role;
            this.node = node;
            this.services = services;
            this.gen = gen;
            this.ts = ts;
        }
    }

    /** Nodo del Campo de Datos tal como lo ve el gestor. */
    public static final class NodeInfo {
        public final String id;
        public final int port;
        public final int peers;
        public final int cells;
        final long ts;

        NodeInfo(String id, int port, int peers, int cells, long ts) {
            this.id = id;
            this.port = port;
            this.peers = peers;
            this.cells = cells;
            this.ts = ts;
        }
    }

    private final String managerId;
    private volatile String host;
    private volatile int port;
    private volatile PrintWriter out;
    private volatile boolean connected = false;
    private volatile Thread netThread;
    private volatile int session = 0;

    private final ConcurrentHashMap<String, CellInfo> cells = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, NodeInfo> nodes = new ConcurrentHashMap<>();
    private final Path servicesDir = Paths.get(System.getProperty("ads.servicios", "servicios"));

    private volatile Consumer<String> logSink = s -> { };

    public ManagerCore(String managerId, String host, int port) {
        this.managerId = managerId;
        this.host = host;
        this.port = port;
    }

    public void setLogSink(Consumer<String> sink) {
        this.logSink = sink;
    }

    public boolean isConnected() {
        return connected;
    }

    public String endpoint() {
        return host + ":" + port;
    }

    // -----------------------------------------------------------------------
    // Conexion (con reconexion; se puede apuntar a otro nodo)
    // -----------------------------------------------------------------------

    /** Conecta (o reconecta) con el nodo indicado. */
    public synchronized void connectTo(String newHost, int newPort) {
        this.host = newHost;
        this.port = newPort;
        final int mySession = ++session;
        PrintWriter old = this.out;
        if (old != null) {
            old.close(); // cierra el socket anterior: el hilo viejo termina
        }
        Thread t = new Thread(() -> connectLoop(mySession), "manager-net");
        t.setDaemon(true);
        netThread = t;
        t.start();
    }

    private void connectLoop(int mySession) {
        while (mySession == session) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 3000);
                socket.setTcpNoDelay(true);
                PrintWriter w = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                this.out = w;
                this.connected = true;
                w.println(Protocol.hello(Protocol.ROLE_MANAGER, managerId));
                logSink.accept("Conectado al nodo " + host + ":" + port);
                String line;
                while (mySession == session && (line = in.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty()) {
                        handle(line);
                    }
                }
            } catch (IOException e) {
                // reintento abajo
            }
            this.connected = false;
            if (mySession == session) {
                this.out = null;
                logSink.accept("Sin conexion con " + host + ":" + port + ". Reintentando...");
                sleep(RECONNECT_DELAY_MS);
            }
        }
    }

    private void handle(String line) {
        Map<String, String> f = Protocol.parse(line);
        long now = System.currentTimeMillis();
        switch (Protocol.typeOf(f)) {
            case Protocol.TOPO: {
                String id = f.getOrDefault("cell", "");
                if (!id.isEmpty()) {
                    cells.put(id, new CellInfo(id, f.getOrDefault("role", "?"), f.getOrDefault("node", "?"),
                            parseServices(f.getOrDefault("svcs", "")), parseInt(f.get("gen")), now));
                }
                break;
            }
            case Protocol.NODE: {
                String id = f.getOrDefault("node", "");
                if (!id.isEmpty()) {
                    nodes.put(id, new NodeInfo(id, parseInt(f.get("port")), parseInt(f.get("peers")),
                            parseInt(f.get("cells")), now));
                }
                break;
            }
            case Protocol.SVC_RESULT:
                logSink.accept(f.getOrDefault("from", "?") + " -> " + f.getOrDefault("action", "")
                        + " " + f.getOrDefault("svc", "") + ": " + f.getOrDefault("status", "")
                        + " (" + f.getOrDefault("detail", "") + ")");
                break;
            case Protocol.CLONE:
                logSink.accept("Autorrecuperacion: " + f.getOrDefault("by", "?") + " clona "
                        + f.getOrDefault("svc", "") + " -> " + f.getOrDefault("child", "?"));
                break;
            case Protocol.SVC_LEAVE:
                logSink.accept("Baja voluntaria: " + f.getOrDefault("cell", "?") + " retiro "
                        + f.getOrDefault("svc", ""));
                break;
            default:
                break;
        }
    }

    // -----------------------------------------------------------------------
    // Topologia
    // -----------------------------------------------------------------------

    /** Celulas vigentes (anunciadas en los ultimos segundos), ordenadas por id. */
    public List<CellInfo> cells() {
        long cutoff = System.currentTimeMillis() - EXPIRY_MS;
        List<CellInfo> l = new ArrayList<>();
        cells.entrySet().removeIf(e -> e.getValue().ts < cutoff);
        l.addAll(cells.values());
        Collections.sort(l, (a, b) -> a.id.compareTo(b.id));
        return l;
    }

    /** Nodos vigentes, ordenados por id. */
    public List<NodeInfo> nodes() {
        long cutoff = System.currentTimeMillis() - EXPIRY_MS;
        List<NodeInfo> l = new ArrayList<>();
        nodes.entrySet().removeIf(e -> e.getValue().ts < cutoff);
        l.addAll(nodes.values());
        Collections.sort(l, (a, b) -> a.id.compareTo(b.id));
        return l;
    }

    // -----------------------------------------------------------------------
    // Catalogo de servicios disponibles en disco
    // -----------------------------------------------------------------------

    /** servicio -> versiones disponibles, segun servicios/catalogo.properties. */
    public Map<String, List<String>> catalog() {
        Map<String, List<String>> m = new TreeMap<>();
        Path cat = servicesDir.resolve("catalogo.properties");
        if (!Files.isRegularFile(cat)) {
            return m;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(cat)) {
            p.load(in);
        } catch (IOException e) {
            return m;
        }
        for (String key : p.stringPropertyNames()) {
            if (key.endsWith(".class")) {
                String name = key.substring(0, key.length() - ".class".length());
                int i = name.lastIndexOf('-');
                if (i > 0) {
                    m.computeIfAbsent(name.substring(0, i), k -> new ArrayList<>()).add(name.substring(i + 1));
                }
            }
        }
        for (List<String> v : m.values()) {
            Collections.sort(v);
        }
        return m;
    }

    // -----------------------------------------------------------------------
    // Ordenes
    // -----------------------------------------------------------------------

    public boolean install(String cell, String svc, String version) {
        return command(Protocol.ACT_INSTALL, cell, svc, version);
    }

    public boolean remove(String cell, String svc) {
        return command(Protocol.ACT_REMOVE, cell, svc, "");
    }

    public boolean update(String cell, String svc, String version) {
        return command(Protocol.ACT_UPDATE, cell, svc, version);
    }

    /** Simula la falla abrupta de una celula. */
    public boolean killCell(String cell) {
        return command(Protocol.ACT_KILL, cell, "", "");
    }

    /** Simula la caida de un nodo. */
    public boolean killNode(String node) {
        return command(Protocol.ACT_KILL, node, "", "");
    }

    private boolean command(String action, String target, String svc, String version) {
        PrintWriter w = this.out;
        if (w == null || !connected) {
            logSink.accept("No hay conexion con un nodo: orden " + action + " no enviada.");
            return false;
        }
        synchronized (this) {
            w.println(Protocol.svcCommand(action, target, svc, version, Protocol.DEFAULT_TTL));
            logSink.accept("Orden enviada: " + action + " " + svc + " " + version + " -> " + target);
            return !w.checkError();
        }
    }

    // -----------------------------------------------------------------------
    // Agregar componentes a la topologia (procesos locales)
    // -----------------------------------------------------------------------

    /** Lanza una celula vacia conectada al puerto de un nodo. Devuelve su id. */
    public String spawnEmptyCell(int nodePort) throws IOException {
        String id = "X-" + Protocol.newSession();
        List<String> args = new ArrayList<>();
        args.add(id);
        args.add("localhost");
        args.add(Integer.toString(nodePort));
        Launcher.launch(id, propsWithServicesDir(), "server.Cell", args);
        logSink.accept("Celula vacia " + id + " lanzada en el nodo del puerto " + nodePort);
        return id;
    }

    /** Lanza un nodo nuevo enlazado con todos los nodos conocidos. Devuelve su id. */
    public String spawnNode() throws IOException {
        int maxN = 0;
        int maxPort = 6000;
        List<String> peers = new ArrayList<>();
        for (NodeInfo n : nodes()) {
            peers.add("localhost:" + n.port);
            maxPort = Math.max(maxPort, n.port);
            try {
                maxN = Math.max(maxN, Integer.parseInt(n.id.replaceAll("\\D", "")));
            } catch (NumberFormatException ignored) {
            }
        }
        String id = "N" + (maxN + 1);
        int newPort = maxPort + 1;
        List<String> args = new ArrayList<>();
        args.add(id);
        args.add(Integer.toString(newPort));
        args.addAll(peers);
        Launcher.launch("nodo_" + id, new ArrayList<String>(), "node.Node", args);
        logSink.accept("Nodo " + id + " lanzado en el puerto " + newPort + " (peers: " + peers + ")");
        return id;
    }

    private List<String> propsWithServicesDir() {
        List<String> p = new ArrayList<>();
        p.add("-Dads.servicios=" + servicesDir.toAbsolutePath());
        return p;
    }

    // -----------------------------------------------------------------------

    private static Map<String, String> parseServices(String s) {
        Map<String, String> m = new TreeMap<>();
        if (s == null || s.isEmpty()) {
            return m;
        }
        for (String part : s.split(",")) {
            String[] kv = part.split(":", 2);
            m.put(kv[0], kv.length > 1 ? kv[1] : "");
        }
        return m;
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
