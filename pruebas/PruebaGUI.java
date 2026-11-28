import client.CalculatorClient;
import common.Launcher;
import manager.ManagerCore;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Prueba de los escenarios 1 a 3 con las GUI reales (ventanas Swing de client.CalculatorClient).
 *
 * Levanta 4 nodos y 16 servidores (con la autorrecuperacion desactivada, para que las celulas
 * detenidas no se reemplacen y se vea la falta de ACK), abre las 4 GUI en este mismo proceso,
 * escribe las operaciones en sus campos, pulsa "Enviar" y guarda cada ventana como PNG en
 * capturas/. Comprueba en la tabla de cada GUI el folio, la fase, los ACK y el resultado.
 *
 * Ejecutar con pruebas/correr_prueba_gui.sh. Escribe PASS/FAIL por cada comprobacion.
 */
public class PruebaGUI {

    static int pass = 0;
    static int fail = 0;
    static final long T0 = System.currentTimeMillis();
    static final Path PIDS = Paths.get(".pids");
    static final CalculatorClient[] gui = new CalculatorClient[5];

    static void say(String s) {
        System.out.printf("[%3ds] %s%n", (System.currentTimeMillis() - T0) / 1000, s);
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

    // ------------------------------------------------------------------ acceso a la GUI

    static Object field(Object o, String name) throws Exception {
        Field f = CalculatorClient.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    static void call(Object o, String name) throws Exception {
        Method m = CalculatorClient.class.getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(o);
    }

    /** Abre una GUI igual que su main(): ventana en el hilo de Swing y red en segundo plano. */
    static CalculatorClient abrirGui(int n) throws Exception {
        CalculatorClient c = new CalculatorClient("G" + n, "localhost", 6000 + n, 2);
        SwingUtilities.invokeAndWait(() -> {
            try {
                call(c, "buildGui");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        call(c, "startNetworking");
        JFrame f = (JFrame) field(c, "frame");
        SwingUtilities.invokeAndWait(() -> f.setLocation(40 * n, 40 * n));
        return c;
    }

    /** Escribe a, operador y b en la GUI y pulsa Enviar (como haria el usuario). */
    static void enviar(int n, String a, String op, String b) throws Exception {
        CalculatorClient c = gui[n];
        JTextField f1 = (JTextField) field(c, "operand1Field");
        JTextField f2 = (JTextField) field(c, "operand2Field");
        @SuppressWarnings("unchecked")
        JComboBox<String> box = (JComboBox<String>) field(c, "operatorBox");
        JButton send = (JButton) field(c, "sendButton");
        SwingUtilities.invokeAndWait(() -> {
            f1.setText(a);
            box.setSelectedItem(op);
            f2.setText(b);
            send.doClick();
        });
        say("G" + n + " envia " + a + " " + op + " " + b);
    }

    /** Fila i de la tabla de eventos de la GUI n (columnas: Hora, Folio, Fase, Codigo, ACK, Huella, Servidor, Expresion, Resultado). */
    static String[] fila(int n, int i) throws Exception {
        DefaultTableModel m = (DefaultTableModel) field(gui[n], "tableModel");
        final String[][] r = new String[1][];
        SwingUtilities.invokeAndWait(() -> {
            if (i < m.getRowCount()) {
                r[0] = new String[m.getColumnCount()];
                for (int c = 0; c < m.getColumnCount(); c++) {
                    Object v = m.getValueAt(i, c);
                    r[0][c] = v == null ? "" : v.toString();
                }
            }
        });
        return r[0];
    }

    static int filas(int n) throws Exception {
        DefaultTableModel m = (DefaultTableModel) field(gui[n], "tableModel");
        final int[] r = new int[1];
        SwingUtilities.invokeAndWait(() -> r[0] = m.getRowCount());
        return r[0];
    }

    /** Espera hasta que la fila i de la GUI n llegue a la fase indicada. */
    static String[] esperarFase(int n, int i, String fase, long maxMs) throws Exception {
        long end = System.currentTimeMillis() + maxMs;
        String[] r = null;
        while (System.currentTimeMillis() < end) {
            r = fila(n, i);
            if (r != null && fase.equals(r[2])) {
                return r;
            }
            sleep(250);
        }
        return r;
    }

    /** Imagen de la ventana de la GUI n, con una franja superior que muestra el titulo de la ventana. */
    static BufferedImage imagen(int n) throws Exception {
        JFrame f = (JFrame) field(gui[n], "frame");
        final BufferedImage[] out = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
            Container c = f.getContentPane();
            int bar = 26;
            BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight() + bar, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new java.awt.Color(0x2b, 0x3a, 0x4a));
            g.fillRect(0, 0, img.getWidth(), bar);
            g.setColor(java.awt.Color.WHITE);
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 13));
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.drawString(f.getTitle(), 10, 18);
            g.translate(0, bar);
            c.paint(g);
            g.dispose();
            out[0] = img;
        });
        return out[0];
    }

    static void captura(int n, String archivo) throws Exception {
        ImageIO.write(imagen(n), "png", new File("capturas", archivo));
        say("captura guardada: capturas/" + archivo);
    }

    /** Las cuatro GUI en una sola imagen (una debajo de otra), recortadas a la zona con filas. */
    static void capturaCuatro(String archivo) throws Exception {
        List<BufferedImage> imgs = new ArrayList<>();
        for (int n = 1; n <= 4; n++) {
            BufferedImage i = imagen(n);
            imgs.add(i.getSubimage(0, 0, i.getWidth(), Math.min(i.getHeight(), 230)));
        }
        int w = imgs.get(0).getWidth();
        int h = 0;
        for (BufferedImage i : imgs) {
            h += i.getHeight() + 6;
        }
        BufferedImage all = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = all.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        int y = 0;
        for (BufferedImage i : imgs) {
            g.drawImage(i, 0, y, null);
            y += i.getHeight() + 6;
        }
        g.dispose();
        ImageIO.write(all, "png", new File("capturas", archivo));
        say("captura guardada: capturas/" + archivo);
    }

    /** Numero de ACK recibidos segun la columna ACK ("3/4 (min 2) ..."). */
    static int acks(String[] r) {
        try {
            return Integer.parseInt(r[4].substring(0, r[4].indexOf('/')).trim());
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static String resumen(String[] r) {
        return r == null ? "(sin fila)" : "folio=" + r[1] + " fase=" + r[2] + " ACK=" + r[4]
                + " huella=" + r[5] + " servidor=" + r[6] + " " + r[7] + " = " + r[8];
    }

    // ------------------------------------------------------------------ escenarios

    public static void main(String[] args) throws Exception {
        try {
            ejecutar();
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("ERROR en la prueba: " + t);
            System.exit(3); // las ventanas Swing no deben dejar viva la JVM
        }
    }

    static void ejecutar() throws Exception {
        try (ServerSocket ss = new ServerSocket(6001)) {
            // puerto libre
        } catch (java.io.IOException e) {
            System.err.println("El puerto 6001 ya esta en uso: detenga antes el sistema (./detener.sh).");
            System.exit(2);
        }
        Files.write(PIDS, new byte[0]);
        Files.createDirectories(Paths.get("capturas"));
        try {
            escenarios();
        } finally {
            for (String l : Files.readAllLines(PIDS)) {
                if (!l.trim().isEmpty()) {
                    ProcessHandle.of(Long.parseLong(l.trim())).ifPresent(ProcessHandle::destroyForcibly);
                }
            }
            Files.deleteIfExists(PIDS);
            say("Sistema detenido.");
        }
        say("RESUMEN: " + pass + " PASS, " + fail + " FAIL");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void escenarios() throws Exception {
        say("Arrancando 4 nodos y 16 servidores (autorrecuperacion desactivada)...");
        for (int n = 1; n <= 4; n++) {
            List<String> a = new ArrayList<>(Arrays.asList("N" + n, Integer.toString(6000 + n)));
            for (int m = 1; m <= 4; m++) {
                if (m != n) {
                    a.add("localhost:" + (6000 + m));
                }
            }
            Launcher.launch("N" + n, new ArrayList<String>(), "node.Node", a);
        }
        sleep(3000);
        for (int n = 1; n <= 4; n++) {
            for (String op : new String[]{"SUMA", "RESTA", "MULT", "DIV"}) {
                Launcher.launch("S" + n + "-" + op, Arrays.asList("-Dads.heal=false"), "server.CalculationServer",
                        Arrays.asList("S" + n + "-" + op, op, "localhost", Integer.toString(6000 + n)));
            }
        }
        sleep(5000);
        for (int n = 1; n <= 4; n++) {
            gui[n] = abrirGui(n);
        }
        sleep(5000);

        // ---- Escenarios 1 y 2: foliado y solicitudes simultaneas -------------------
        say("=== ESCENARIOS 1 y 2: foliado y solicitudes simultaneas ===");
        enviar(1, "7", "-", "4");
        enviar(2, "10", "/", "2");
        enviar(3, "10", "+", "5");
        enviar(4, "6", "/", "2");
        enviar(2, "3", "*", "3");
        enviar(4, "1", "*", "2");
        String[][] esperado = {null, {"3"}, {"5", "9"}, {"15"}, {"3", "2"}};
        for (int n = 1; n <= 4; n++) {
            for (int i = 0; i < esperado[n].length; i++) {
                esperarFase(n, i, "FINALIZADO", 10000);
                sleep(n == 1 && i == 0 ? 3500 : 0); // ventana de ACK tardios
                String[] r = fila(n, i);
                check("G" + n + " fila " + (i + 1) + ": " + resumen(r),
                        r != null && "FINALIZADO".equals(r[2]) && esperado[n][i].equals(r[8])
                                && r[1].startsWith("G" + n + "-") && r[4].startsWith("4/4"));
            }
            check("G" + n + " muestra solo sus propios folios (" + filas(n) + " filas)",
                    filas(n) == esperado[n].length);
        }
        capturaCuatro("cap_01_foliado_cuatro_GUI.png");

        // ---- Escenario 3a: un servidor caido, el evento continua --------------------
        say("=== ESCENARIO 3a: una celula de suma caida ===");
        ManagerCore core = new ManagerCore("PRUEBA-GUI", "localhost", 6001);
        core.connectTo("localhost", 6001);
        sleep(2000);
        core.killCell("S2-SUMA");
        sleep(8000);
        enviar(1, "25", "+", "15");
        esperarFase(1, 1, "FINALIZADO", 12000);
        sleep(3500); // ventana de ACK tardios
        String[] r = fila(1, 1);
        check("G1 25 + 15 FINALIZADO con 3 de 4 ACK y S2-SUMA ausente: " + resumen(r),
                r != null && "FINALIZADO".equals(r[2]) && "40".equals(r[8])
                        && r[4].startsWith("3/4") && r[4].contains("ausentes: S2-SUMA") && !r[4].contains("S4-SUMA"));
        captura(1, "cap_02_ACK_ausentes_G1.png");

        // ---- Escenario 3b: por debajo del minimo, el evento se aborta ---------------
        say("=== ESCENARIO 3b: solo queda una celula de suma ===");
        core.killCell("S1-SUMA");
        core.killCell("S3-SUMA");
        sleep(8000);
        enviar(1, "8", "+", "2");
        r = esperarFase(1, 2, "PROCESADO", 8000);
        check("G1 8 + 2 queda retenido en PROCESADO con 1 ACK: " + resumen(r),
                r != null && "PROCESADO".equals(r[2]) && r[4].startsWith("1/4"));
        captura(1, "cap_03_reintento_procesado_G1.png");
        r = esperarFase(1, 2, "ABORTADO", 30000);
        check("G1 8 + 2 termina ABORTADO por ACK insuficientes: " + resumen(r),
                r != null && "ABORTADO".equals(r[2]));
        captura(1, "cap_04_ABORTADO_G1.png");
    }
}
