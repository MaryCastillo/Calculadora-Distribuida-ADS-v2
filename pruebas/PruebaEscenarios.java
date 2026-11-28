import common.Launcher;
import common.Protocol;
import manager.ManagerCore;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Prueba automatica de los escenarios 4 a 8 del tercer parcial contra el sistema completo
 * (4 nodos + 16 servidores + 4 GUIs). Por defecto ella misma levanta el sistema, lo prueba y lo
 * detiene (funciona igual en Windows y macOS). Con el argumento --existente usa un sistema que ya
 * esta corriendo en localhost:6001. Usa el Gestor (ManagerCore) para dar ordenes y consultar la
 * topologia, y un cliente minimo para enviar operaciones.
 *
 * Ejecutar con pruebas\correr_pruebas.bat. Escribe PASS/FAIL por cada comprobacion.
 */
public class PruebaEscenarios {

    static ManagerCore core;
    static int pass = 0;
    static int fail = 0;
    static long t0 = System.currentTimeMillis();

    // ------------------------------------------------------------------ utilidades

    static void say(String s) {
        System.out.printf("[%3ds] %s%n", (System.currentTimeMillis() - t0) / 1000, s);
    }

    static void check(String what, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
        }
        say((ok ? "PASS  " : "FAIL  ") + what);
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Celulas SERVER que tienen activo el servicio. */
    static List<ManagerCore.CellInfo> withService(String svc) {
        List<ManagerCore.CellInfo> l = new ArrayList<>();
        for (ManagerCore.CellInfo c : core.cells()) {
            if ("SERVER".equals(c.role) && c.services.containsKey(svc)) {
                l.add(c);
            }
        }
        return l;
    }

    static int clonesOf(String svc) {
        int n = 0;
        for (ManagerCore.CellInfo c : withService(svc)) {
            if (c.gen > 0) {
                n++;
            }
        }
        return n;
    }

    static ManagerCore.CellInfo cell(String id) {
        for (ManagerCore.CellInfo c : core.cells()) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    static boolean hasNode(String id) {
        for (ManagerCore.NodeInfo n : core.nodes()) {
            if (n.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    static boolean waitFor(long maxMs, java.util.function.BooleanSupplier cond) {
        long end = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < end) {
            if (cond.getAsBoolean()) {
                return true;
            }
            sleep(500);
        }
        return cond.getAsBoolean();
    }

    /** Resultado de enviar una operacion: ACK recibidos y respuesta. */
    static final class OpResult {
        final Set<String> acks = new HashSet<>();
        String result = null;
    }

    static int opSeq = 0;

    /** Envia una OP_REQ como GUI de prueba desde el puerto indicado y espera 3.5 s. */
    static OpResult op(int port, String cc, String a, String b) throws Exception {
        OpResult r = new OpResult();
        String folio = "TST-" + System.nanoTime() % 100000 + "-" + (++opSeq);
        try (Socket s = new Socket("localhost", port)) {
            PrintWriter w = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            s.setSoTimeout(300);
            w.println(Protocol.hello(Protocol.ROLE_GUI, "TST"));
            sleep(600);
            w.println(Protocol.opRequest(UUID.randomUUID().toString(), folio, cc, "TST", "N?", a, b, 16));
            long end = System.currentTimeMillis() + 3500;
            while (System.currentTimeMillis() < end) {
                String line;
                try {
                    line = in.readLine();
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                if (line == null) {
                    break;
                }
                Map<String, String> f = Protocol.parse(line);
                if (!folio.equals(f.get("folio"))) {
                    continue;
                }
                if (Protocol.ACK.equals(f.get("type"))) {
                    r.acks.add(f.get("from"));
                } else if (Protocol.OP_RES.equals(f.get("type")) && r.result == null) {
                    r.result = f.get("result");
                }
            }
        }
        return r;
    }

    // ------------------------------------------------------------------ escenarios

    public static void main(String[] args) throws Exception {
        boolean propio = !(args.length > 0 && "--existente".equals(args[0]));
        if (propio) {
            arrancarSistema();
        }
        try {
            escenarios();
        } finally {
            if (propio) {
                detenerSistema();
            }
        }
        System.exit(fail == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ arranque y parada

    private static final Path PIDS = Paths.get(".pids");

    /** Levanta 4 nodos, 16 servidores y 4 GUI como procesos independientes (como INICIAR_PROYECTO). */
    static void arrancarSistema() throws Exception {
        try (ServerSocket ss = new ServerSocket(6001)) {
            // el puerto esta libre
        } catch (java.io.IOException e) {
            System.err.println("El puerto 6001 ya esta en uso: detenga antes el sistema (DETENER_PROYECTO.bat).");
            System.exit(2);
        }
        Files.write(PIDS, new byte[0]); // los procesos (y los clones) registran aqui su pid
        say("Arrancando 4 nodos, 16 servidores y 4 GUI...");
        List<String> sinProps = new ArrayList<>();
        for (int n = 1; n <= 4; n++) {
            List<String> a = new ArrayList<>(Arrays.asList("N" + n, Integer.toString(6000 + n)));
            for (int m = 1; m <= 4; m++) {
                if (m != n) {
                    a.add("localhost:" + (6000 + m));
                }
            }
            Launcher.launch("N" + n, sinProps, "node.Node", a);
        }
        sleep(3000);
        for (int n = 1; n <= 4; n++) {
            for (String op : new String[]{"SUMA", "RESTA", "MULT", "DIV"}) {
                Launcher.launch("S" + n + "-" + op, sinProps, "server.CalculationServer",
                        Arrays.asList("S" + n + "-" + op, op, "localhost", Integer.toString(6000 + n)));
            }
        }
        sleep(5000);
        for (int n = 1; n <= 4; n++) {
            Launcher.launch("G" + n, sinProps, "client.CalculatorClient",
                    Arrays.asList("G" + n, "localhost", Integer.toString(6000 + n)));
        }
        sleep(4000);
    }

    /** Cierra todos los procesos registrados en .pids (nodos, celulas, GUI, clones y lanzados por el gestor). */
    static void detenerSistema() {
        try {
            if (Files.exists(PIDS)) {
                for (String l : Files.readAllLines(PIDS)) {
                    if (!l.trim().isEmpty()) {
                        ProcessHandle.of(Long.parseLong(l.trim())).ifPresent(ProcessHandle::destroyForcibly);
                    }
                }
                Files.delete(PIDS);
            }
            say("Sistema detenido.");
        } catch (java.io.IOException | RuntimeException e) {
            System.err.println("No se pudo detener todo: " + e);
        }
    }

    // ------------------------------------------------------------------ escenarios

    static void escenarios() throws Exception {
        core = new ManagerCore("PRUEBA", "localhost", 6001);
        core.setLogSink(s -> say("   gestor: " + s));
        core.connectTo("localhost", 6001);
        check("el gestor ve los 4 nodos y las 20 celulas (16 servidores + 4 GUI)",
                waitFor(15000, () -> core.nodes().size() == 4 && core.cells().size() == 20));

        // ---- Escenario 4: carga dinamica de microservicios --------------------------
        say("=== ESCENARIO 4: carga dinamica ===");
        String x = core.spawnEmptyCell(6001);
        check("la celula nueva " + x + " arranca SIN servicios",
                waitFor(15000, () -> cell(x) != null && cell(x).services.isEmpty()));
        OpResult r = op(6004, Protocol.SUM_REQ, "5", "3");
        check("sin servicio, " + x + " no confirma (ACK) la suma: ACK de " + r.acks, !r.acks.contains(x));
        core.install(x, "SUMA", "1.0");
        check("tras INSTALL, la topologia muestra SUMA 1.0 en " + x,
                waitFor(8000, () -> cell(x) != null && "1.0".equals(cell(x).services.get("SUMA"))));
        r = op(6004, Protocol.SUM_REQ, "5", "3");
        check("la celula con el servicio recien cargado confirma la suma (ACK de " + r.acks + ")",
                r.acks.contains(x));

        // ---- Escenario 5: baja y modificacion ---------------------------------------
        // Se dejan DOS celulas con SUMA (S4-SUMA y la nueva): las GUI exigen Min. # ACK = 2,
        // asi que con una sola celula el evento se abortaria (comportamiento correcto).
        say("=== ESCENARIO 5: baja y modificacion ===");
        for (String s : Arrays.asList("S1-SUMA", "S2-SUMA", "S3-SUMA")) {
            core.remove(s, "SUMA"); // baja voluntaria de 3 originales
        }
        check("tras 3 bajas voluntarias quedan 2 celulas con SUMA (S4-SUMA y " + x + ")",
                waitFor(10000, () -> withService("SUMA").size() == 2));
        sleep(14000);
        check("la baja voluntaria NO dispara clonacion (clones de SUMA = 0, celulas con SUMA = "
                + withService("SUMA").size() + ")", clonesOf("SUMA") == 0 && withService("SUMA").size() == 2);
        r = op(6004, Protocol.SUM_REQ, "5", "3");
        check("SUMA v1.0 responde 5 + 3 = '8' con 2 ACK (minimo de la GUI) (obtenido: " + r.result
                + ", ACK=" + r.acks + ")", "8".equals(r.result) && r.acks.size() >= 2);
        core.update(x, "SUMA", "2.0");
        core.update("S4-SUMA", "SUMA", "2.0");
        check("tras UPDATE, la topologia muestra SUMA 2.0 en las dos celulas", waitFor(8000, () ->
                cell(x) != null && "2.0".equals(cell(x).services.get("SUMA"))
                        && cell("S4-SUMA") != null && "2.0".equals(cell("S4-SUMA").services.get("SUMA"))));
        r = op(6004, Protocol.SUM_REQ, "5", "3");
        check("SUMA v2.0 responde 5 + 3 = '8.00' con 2 ACK (obtenido: " + r.result + ", ACK=" + r.acks + ")",
                "8.00".equals(r.result) && r.acks.size() >= 2);
        core.remove(x, "SUMA");
        check("tras REMOVE, " + x + " queda sin servicios",
                waitFor(8000, () -> cell(x) != null && cell(x).services.isEmpty()));
        r = op(6004, Protocol.SUM_REQ, "5", "3");
        check(x + " deja de atender SUM_REQ y solo queda 1 ACK (< minimo 2: la GUI abortaria) (ACK="
                + r.acks + ")", !r.acks.contains(x) && r.acks.size() == 1);

        // ---- Escenarios 6 y 7: falla, autorrecuperacion y prevencion del cancer ------
        say("=== ESCENARIO 6: falla y autorrecuperacion (servicio MULT) ===");
        check("MULT arranca con 4 celulas", withService("MULT").size() == 4);
        core.killCell("S2-MULT");
        check("se detecta la perdida: S2-MULT desaparece de la topologia",
                waitFor(15000, () -> cell("S2-MULT") == null));
        check("durante la falla MULT sigue respondiendo",
                "42".equals(op(6004, Protocol.MUL_REQ, "6", "7").result));
        check("el sistema clona y MULT vuelve a 4 celulas (con 1 clon)",
                waitFor(45000, () -> withService("MULT").size() == 4 && clonesOf("MULT") == 1));
        say("=== ESCENARIO 7: prevencion del 'cancer' ===");
        boolean stable = true;
        for (int i = 0; i < 6 && stable; i++) {
            sleep(5000);
            stable = withService("MULT").size() == 4 && clonesOf("MULT") == 1;
        }
        check("30 s despues MULT sigue en 4 celulas y 1 solo clon (la clonacion se detuvo)", stable);

        // ---- Escenario 8: cambio de topologia ---------------------------------------
        say("=== ESCENARIO 8: cambio de topologia ===");
        String n5 = core.spawnNode();
        check("el nuevo nodo " + n5 + " aparece en la topologia", waitFor(15000, () -> hasNode(n5)));
        int clonesDivAntes = clonesOf("DIV");
        core.killNode("N3");
        check("tras la caida de N3 el gestor deja de ver el nodo", waitFor(15000, () -> !hasNode("N3")));
        r = op(6004, Protocol.DIV_REQ, "10", "4");
        check("DIV 10 / 4 responde '2.5' sin N3 (obtenido: " + r.result + ")", "2.5".equals(r.result));
        check("las celulas aisladas con N3 se reemplazan: DIV vuelve a 4 celulas visibles",
                waitFor(60000, () -> withService("DIV").size() == 4));
        check("DIV tiene 1 clon nuevo (antes " + clonesDivAntes + ", ahora " + clonesOf("DIV") + ")",
                clonesOf("DIV") == clonesDivAntes + 1);

        say("--- N3 vuelve: sus celulas reaparecen y el exceso se corrige ---");
        Launcher.launch("N3-reinicio", new ArrayList<String>(), "node.Node",
                Arrays.asList("N3", "6003", "localhost:6001", "localhost:6002", "localhost:6004"));
        check("N3 vuelve a la topologia", waitFor(20000, () -> hasNode("N3")));
        check("DIV llega a 5 celulas momentaneamente (exceso)", waitFor(30000, () -> withService("DIV").size() >= 5));
        check("el exceso sostenido se corrige: el clon se apaga y DIV vuelve a 4 sin clones de mas",
                waitFor(60000, () -> withService("DIV").size() == 4 && clonesOf("DIV") == clonesDivAntes));

        say("RESUMEN: " + pass + " PASS, " + fail + " FAIL");
    }
}
