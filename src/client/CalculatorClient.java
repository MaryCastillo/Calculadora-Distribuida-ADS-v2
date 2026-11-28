package client;

import common.CsvStore;
import common.Protocol;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Celula GUI de la arquitectura ADS (tercer parcial: foliado, huella, ACK y eventos).
 *
 * Cada solicitud es un EVENTO identificado por un FOLIO (guiId-sesion-n). Fases:
 *   INICIO       la GUI emitio la OP_REQ con su folio.
 *   REINTENTANDO se reenvio con el mismo folio (nuevo msgId).
 *   CONFIRMADO   se recibieron al menos "Min. # ACK" ACK distintos para el folio.
 *   PROCESADO    llego una respuesta pero el evento aun no esta confirmado (retenida).
 *   FINALIZADO   evento confirmado y respuesta aceptada: es la unica que se muestra.
 *   ABORTADO     se agotaron los reintentos sin confirmar el evento o sin respuesta.
 *
 * Tolerancia a fallas: el evento continua con Min. # ACK aunque falten algunas celulas;
 * al finalizar se registran las celulas ausentes (esperadas segun PRESENCE y sin ACK).
 *
 * La GUI solo acepta mensajes con target propio y folio pendiente propio; el resto se ignora.
 *
 * Uso:
 *   java client.CalculatorClient <guiId> [host] [puerto] [minAck]
 */
public class CalculatorClient {

    private static final long REQUEST_TIMEOUT_MS = 4_000L;
    private static final int MAX_RETRIES = 3;
    private static final long RECONNECT_DELAY_MS = 1_500L;
    /**
     * Un servidor sin PRESENCE por este tiempo deja de figurar como "esperado".
     * Solo afecta a lo que la GUI MUESTRA (x/y y celulas ausentes); no interviene en
     * cuando se confirma un evento (eso depende solo de Min. # ACK). Es mas largo que
     * la expiracion de los servidores (6 s) para que la ausencia siga visible un rato.
     */
    private static final long PRESENCE_EXPIRY_MS = 60_000L;
    private static final int DEFAULT_MIN_ACK = 2;

    private enum Fase { INICIO, REINTENTANDO, CONFIRMADO, PROCESADO, FINALIZADO, ABORTADO }

    /** Datos de un evento (solicitud) en curso. */
    private static final class Request {
        final String folio;
        final String cc;
        final String service;
        final String a;
        final String b;
        final String expression;
        final int rowIndex;
        volatile String msgId;
        volatile int attempts;
        volatile Fase fase = Fase.INICIO;
        volatile String huella = "";
        /** Servidores que enviaron ACK para este folio. */
        final Set<String> acks = ConcurrentHashMap.newKeySet();
        /** Servidores esperados (vivos segun PRESENCE) al emitir el ultimo intento. */
        volatile Set<String> expected = new TreeSet<>();
        /** Primera respuesta recibida, retenida hasta que el evento este confirmado. */
        volatile Map<String, String> held;

        Request(String folio, String cc, String service, String a, String b,
                String expression, int rowIndex) {
            this.folio = folio;
            this.cc = cc;
            this.service = service;
            this.a = a;
            this.b = b;
            this.expression = expression;
            this.rowIndex = rowIndex;
        }
    }

    private final String guiId;
    private final String host;
    private final int port;
    private final int minAck;
    private final String session = Protocol.newSession();
    private final CsvStore store;

    private volatile String myNode = "?";
    private volatile PrintWriter out;
    private volatile boolean connected = false;

    private final ConcurrentHashMap<String, Request> pending = new ConcurrentHashMap<>();
    /**
     * Eventos recien cerrados (FINALIZADO o ABORTADO). Durante unos segundos se siguen contando
     * los ACK que lleguen tarde, para que la lista de "ausentes" no incluya celulas que solo
     * respondieron despues de alcanzar el minimo.
     */
    private final ConcurrentHashMap<String, Request> recentlyClosed = new ConcurrentHashMap<>();
    private static final long LATE_ACK_WINDOW_MS = 3_000L;
    /** Vista de servidores vivos: servicio -> (serverId -> ultima PRESENCE en ms). */
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> liveView =
            new ConcurrentHashMap<>();
    private final AtomicInteger requestSeq = new AtomicInteger(0);
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

    // Interfaz.
    private JFrame frame;
    private JTextField operand1Field;
    private JTextField operand2Field;
    private JComboBox<String> operatorBox;
    private JButton sendButton;
    private JLabel statusLabel;
    private DefaultTableModel tableModel;

    public CalculatorClient(String guiId, String host, int port, int minAck) {
        this.guiId = guiId;
        this.host = host;
        this.port = port;
        this.minAck = minAck;
        this.store = new CsvStore("gui_" + guiId + "_historial.csv",
                "timestamp,tipo,fase,msgId,folio,cc,guiId,nodo,huella,servidor,acks,expresion,resultado");
    }

    public static void main(String[] args) {
        String guiId = args.length >= 1 ? args[0] : "G1";
        String host = args.length >= 2 ? args[1] : "localhost";
        int port = 6001;
        if (args.length >= 3) {
            try {
                port = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                System.err.println("Puerto invalido, usando 6001.");
            }
        }
        int minAck = DEFAULT_MIN_ACK;
        if (args.length >= 4) {
            try {
                minAck = Math.max(1, Integer.parseInt(args[3]));
            } catch (NumberFormatException e) {
                System.err.println("Min. # ACK invalido, usando " + DEFAULT_MIN_ACK + ".");
            }
        }
        CalculatorClient client = new CalculatorClient(guiId, host, port, minAck);
        SwingUtilities.invokeLater(client::buildGui);
        client.startNetworking();
    }

    // ---------------------------------------------------------------------
    // Interfaz grafica
    // ---------------------------------------------------------------------

    private void buildGui() {
        frame = new JFrame("Calculadora ADS - Celula GUI " + guiId + "  (Min. # ACK = " + minAck + ")");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(1100, 500);
        frame.setLayout(new BorderLayout(8, 8));

        JPanel inputPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        inputPanel.setBorder(BorderFactory.createTitledBorder("Nueva operacion"));

        operand1Field = new JTextField(8);
        operand2Field = new JTextField(8);
        operatorBox = new JComboBox<>(new String[]{"+", "-", "*", "/"});
        sendButton = new JButton("Enviar");

        inputPanel.add(new JLabel("Operando 1:"));
        inputPanel.add(operand1Field);
        inputPanel.add(operatorBox);
        inputPanel.add(new JLabel("Operando 2:"));
        inputPanel.add(operand2Field);
        inputPanel.add(sendButton);

        tableModel = new DefaultTableModel(new Object[]{
                "Hora", "Folio", "Fase", "Codigo", "ACK", "Huella", "Servidor", "Expresion", "Resultado"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable table = new JTable(tableModel);
        // Anchos pensados para leer completos la fase, el ACK (con celulas ausentes)
        // y el resultado/motivo. Con la ventana mas angosta se reducen proporcionalmente.
        int[] widths = {130, 120, 100, 80, 250, 130, 90, 100, 200};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.setRowHeight(22);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createTitledBorder(
                "Eventos (una fila por folio; solo se muestran las respuestas a MIS solicitudes)"));

        statusLabel = new JLabel("Conectando al nodo " + host + ":" + port + " ...");
        statusLabel.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));

        frame.add(inputPanel, BorderLayout.NORTH);
        frame.add(scroll, BorderLayout.CENTER);
        frame.add(statusLabel, BorderLayout.SOUTH);

        sendButton.addActionListener(e -> sendNewRequest());
        operand2Field.addActionListener(e -> sendNewRequest());
        operand1Field.addActionListener(e -> sendNewRequest());

        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private void setStatus(String text) {
        SwingUtilities.invokeLater(() -> statusLabel.setText(text));
    }

    /** Agrega una fila y devuelve su indice. Seguro desde el EDT o fuera de el. */
    private int addRow(Object[] values) {
        final int[] idx = new int[1];
        Runnable r = () -> {
            idx[0] = tableModel.getRowCount();
            tableModel.addRow(values);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(r);
            } catch (Exception e) {
                idx[0] = -1;
            }
        }
        return idx[0];
    }

    /** Actualiza columnas de una fila; los argumentos null se dejan como estan. */
    private void updateRow(int row, String fase, String acks, String huella,
                           String servidor, String resultado) {
        if (row < 0) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (row < tableModel.getRowCount()) {
                if (fase != null) tableModel.setValueAt(fase, row, 2);
                if (acks != null) tableModel.setValueAt(acks, row, 4);
                if (huella != null) tableModel.setValueAt(huella, row, 5);
                if (servidor != null) tableModel.setValueAt(servidor, row, 6);
                if (resultado != null) tableModel.setValueAt(resultado, row, 8);
            }
        });
    }

    // ---------------------------------------------------------------------
    // Red con reconexion automatica
    // ---------------------------------------------------------------------

    private void startNetworking() {
        // Topologia: la GUI se anuncia periodicamente para que el Gestor la vea.
        scheduler.scheduleAtFixedRate(() -> send(Protocol.topo(guiId, Protocol.ROLE_GUI, myNode, "", 0,
                Protocol.DEFAULT_TTL)), 1, 2, TimeUnit.SECONDS);
        Thread t = new Thread(this::connectLoop, "gui-net");
        t.setDaemon(true);
        t.start();
    }

    private void connectLoop() {
        while (true) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 3000);
                socket.setTcpNoDelay(true); // sin retardo de Nagle
                PrintWriter w = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                this.out = w;
                this.connected = true;

                w.println(Protocol.hello(Protocol.ROLE_GUI, guiId));
                setStatus("Conectada al nodo " + host + ":" + port + " como GUI " + guiId + " ...");
                resendPending();

                String line;
                while ((line = in.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty()) {
                        handleLine(line);
                    }
                }
                setStatus("Conexion con el nodo perdida. Reintentando...");
            } catch (IOException e) {
                setStatus("Sin conexion con el nodo (" + e.getMessage() + "). Reintentando...");
            }
            this.connected = false;
            this.out = null;
            sleep(RECONNECT_DELAY_MS);
        }
    }

    private void handleLine(String line) {
        Map<String, String> f = Protocol.parse(line);
        String type = Protocol.typeOf(f);
        switch (type) {
            case Protocol.WELCOME:
                myNode = f.getOrDefault("node", "?");
                setStatus("Conectada al nodo " + myNode + " (" + host + ":" + port
                        + ") como GUI " + guiId + "  |  Min. # ACK = " + minAck);
                break;
            case Protocol.SVC_LEAVE:
                // Baja voluntaria (orden del Gestor): esa celula ya no es "esperada" para el
                // servicio. No es una falla, asi que no debe figurar como ausente.
                handleLeave(f);
                break;
            case Protocol.PRESENCE:
                handlePresence(f);
                break;
            case Protocol.ACK:
                handleAck(f);
                break;
            case Protocol.OP_RES:
                handleResult(f);
                break;
            default:
                break;
        }
    }

    // ---------------------------------------------------------------------
    // PRESENCE: servidores esperados por servicio
    // ---------------------------------------------------------------------

    private void handlePresence(Map<String, String> f) {
        String svc = f.getOrDefault("svc", "");
        String origin = f.getOrDefault("origin", "");
        if (svc.isEmpty() || origin.isEmpty()) {
            return;
        }
        liveView.computeIfAbsent(svc, k -> new ConcurrentHashMap<>())
                .put(origin, System.currentTimeMillis());
    }

    private void handleLeave(Map<String, String> f) {
        Map<String, Long> m = liveView.get(f.getOrDefault("svc", ""));
        if (m != null) {
            m.remove(f.getOrDefault("cell", ""));
        }
    }

    private Set<String> expectedServers(String service) {
        Set<String> set = new TreeSet<>();
        Map<String, Long> m = liveView.get(service);
        if (m == null) {
            return set;
        }
        long cutoff = System.currentTimeMillis() - PRESENCE_EXPIRY_MS;
        for (Map.Entry<String, Long> e : m.entrySet()) {
            if (e.getValue() >= cutoff) {
                set.add(e.getKey());
            }
        }
        return set;
    }

    // ---------------------------------------------------------------------
    // Envio de solicitudes
    // ---------------------------------------------------------------------

    private void sendNewRequest() {
        String op1 = operand1Field.getText().trim();
        String op2 = operand2Field.getText().trim();
        String operator = (String) operatorBox.getSelectedItem();

        if (op1.isEmpty() || op2.isEmpty()) {
            setStatus("Escribe ambos operandos antes de enviar.");
            return;
        }
        String cc = Protocol.reqCodeForOperator(operator);
        String service = Protocol.serviceForReqCode(cc);
        if (cc == null || service == null) {
            setStatus("Operador no soportado: " + operator);
            return;
        }

        String folio = Protocol.newFolio(guiId, session, requestSeq.incrementAndGet());
        String expression = op1 + " " + operator + " " + op2;
        int row = addRow(new Object[]{CsvStore.now(), folio, Fase.INICIO.name(), cc,
                "0/?", "", "-", expression, "(enviando...)"});

        Request req = new Request(folio, cc, service, op1, op2, expression, row);
        pending.put(folio, req);

        store.append(CsvStore.now(), "SOLICITUD", Fase.INICIO.name(), "", folio, cc,
                guiId, myNode, "", "", "", expression, "");

        dispatch(req, false);

        operand1Field.setText("");
        operand2Field.setText("");
        operand1Field.requestFocus();
    }

    /** Envia (o reenvia con el mismo folio) la solicitud y programa su control de tiempo. */
    private void dispatch(Request req, boolean isRetry) {
        synchronized (req) {
            if (req.fase == Fase.FINALIZADO || req.fase == Fase.ABORTADO) {
                return;
            }
            req.attempts++;
            req.msgId = Protocol.newMsgId();
            req.expected = expectedServers(req.service);
            if (isRetry && (req.fase == Fase.INICIO || req.fase == Fase.REINTENTANDO)) {
                req.fase = Fase.REINTENTANDO;
            }
        }

        String msg = Protocol.opRequest(req.msgId, req.folio, req.cc, guiId, myNode,
                req.a, req.b, Protocol.DEFAULT_TTL);
        // Primero se actualiza la pantalla y DESPUES se envia. Si fuera al reves, una
        // respuesta muy rapida podia finalizar el evento antes de que este hilo terminara
        // de armar sus textos, y "Enviada ..." pisaba el estado final en la barra.
        String aviso = req.expected.size() < minAck
                ? "  AVISO: solo " + req.expected.size() + " celula(s) con " + req.service
                  + " y se requieren " + minAck + " ACK; el evento no podra confirmarse."
                : "";
        setStatus((isRetry ? "Reintentando " : "Enviada ") + req.cc + " folio=" + req.folio
                + " (intento " + req.attempts + "): " + req.expression + aviso);
        updateRow(req.rowIndex, req.fase.name() + " (intento " + req.attempts + ")",
                acksText(req, false), null, null, "(esperando...)");

        boolean sent = send(msg);
        if (!sent) {
            updateRow(req.rowIndex, null, null, null, null, "(sin conexion, se reintentara)");
        }

        scheduler.schedule(() -> checkTimeout(req), REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void checkTimeout(Request req) {
        if (!pending.containsKey(req.folio)) {
            return;
        }
        if (req.attempts < MAX_RETRIES) {
            dispatch(req, true);
            return;
        }
        synchronized (req) {
            if (req.fase == Fase.FINALIZADO || req.fase == Fase.ABORTADO) {
                return;
            }
            req.fase = Fase.ABORTADO;
        }
        close(req);

        String motivo = req.held != null
                ? "ACK insuficientes (" + req.acks.size() + " de " + minAck + " minimos)"
                : "sin respuesta tras " + MAX_RETRIES + " intentos";
        updateRow(req.rowIndex, Fase.ABORTADO.name(), acksText(req, true), null, null,
                "(" + motivo + ")");
        setStatus("Evento " + req.folio + " ABORTADO: " + motivo);
        store.append(CsvStore.now(), "RESULTADO", Fase.ABORTADO.name(), "", req.folio, req.cc,
                guiId, myNode, req.huella, "", acksText(req, true), req.expression, motivo);
    }

    // ---------------------------------------------------------------------
    // ACK y respuestas
    // ---------------------------------------------------------------------

    private void handleAck(Map<String, String> f) {
        if (!guiId.equals(f.getOrDefault("target", ""))) {
            return; // ACK de otra GUI
        }
        String folio = f.getOrDefault("folio", "");
        Request req = pending.get(folio);
        String from = f.getOrDefault("from", "");
        if (from.isEmpty()) {
            return;
        }
        if (req == null) {
            handleLateAck(recentlyClosed.get(folio), from, f);
            return;
        }
        if (!req.acks.add(from)) {
            return; // ACK repetido de la misma celula
        }
        String h = f.getOrDefault("huella", "");
        if (!h.isEmpty() && req.huella.isEmpty()) {
            req.huella = h;
        }
        store.append(CsvStore.now(), "ACK", req.fase.name(), f.getOrDefault("msgId", ""), folio,
                req.cc, guiId, myNode, h, from, acksText(req, false), req.expression, "");

        synchronized (req) {
            if (req.acks.size() >= minAck && req.fase != Fase.CONFIRMADO
                    && req.fase != Fase.FINALIZADO && req.fase != Fase.ABORTADO) {
                req.fase = Fase.CONFIRMADO;
            }
        }
        updateRow(req.rowIndex, req.fase.name(), acksText(req, false), req.huella, null, null);
        tryFinalize(req);
    }

    /** ACK que llega despues de cerrar el evento: se registra y se corrige la columna ACK. */
    private void handleLateAck(Request req, String from, Map<String, String> f) {
        if (req == null || !req.acks.add(from)) {
            return;
        }
        String txt = acksText(req, true);
        updateRow(req.rowIndex, null, txt, null, null, null);
        store.append(CsvStore.now(), "ACK-TARDIO", req.fase.name(), f.getOrDefault("msgId", ""), req.folio,
                req.cc, guiId, myNode, f.getOrDefault("huella", ""), from, txt, req.expression, "");
    }

    /** Pasa el evento a la ventana de ACK tardios y lo olvida al vencer. */
    private void close(Request req) {
        pending.remove(req.folio);
        recentlyClosed.put(req.folio, req);
        scheduler.schedule(() -> recentlyClosed.remove(req.folio), LATE_ACK_WINDOW_MS, TimeUnit.MILLISECONDS);
    }

    private void handleResult(Map<String, String> f) {
        if (!guiId.equals(f.getOrDefault("target", ""))) {
            return; // respuesta de otra GUI: no se muestra
        }
        Request req = pending.get(f.getOrDefault("folio", ""));
        if (req == null) {
            return; // folio ajeno, ya finalizado o respuesta tardia/duplicada
        }
        String resCc = f.getOrDefault("cc", "");
        String expectedRes = Protocol.resCodeForReqCode(req.cc);
        if (expectedRes != null && !expectedRes.equals(resCc)) {
            return; // codigo de contenido que no corresponde a la solicitud
        }

        synchronized (req) {
            if (req.held != null || req.fase == Fase.FINALIZADO || req.fase == Fase.ABORTADO) {
                return; // solo se acepta la primera respuesta por folio
            }
            req.held = f;
            if (req.fase != Fase.CONFIRMADO) {
                req.fase = Fase.PROCESADO;
            }
        }
        String h = f.getOrDefault("huella", "");
        if (!h.isEmpty()) {
            req.huella = h;
        }
        updateRow(req.rowIndex, req.fase.name(), acksText(req, false), req.huella, null, null);
        tryFinalize(req);
    }

    /** Finaliza el evento cuando hay respuesta retenida y se alcanzo Min. # ACK. */
    private void tryFinalize(Request req) {
        Map<String, String> r;
        synchronized (req) {
            if (req.fase == Fase.FINALIZADO || req.fase == Fase.ABORTADO) {
                return;
            }
            if (req.held == null || req.acks.size() < minAck) {
                return;
            }
            req.fase = Fase.FINALIZADO;
            r = req.held;
        }
        close(req);

        String server = r.getOrDefault("origin", "");
        String result = r.getOrDefault("result", "");
        String expr = r.getOrDefault("expr", req.expression);
        String ackTxt = acksText(req, true);

        updateRow(req.rowIndex, Fase.FINALIZADO.name(), ackTxt, req.huella, server, result);
        setStatus("Evento " + req.folio + " FINALIZADO: " + expr + " = " + result
                + "  (ACK " + ackTxt + ", atendio " + server + ")");
        store.append(CsvStore.now(), "RESPUESTA", Fase.FINALIZADO.name(), r.getOrDefault("msgId", ""),
                req.folio, r.getOrDefault("cc", ""), guiId, myNode, req.huella, server,
                ackTxt, expr, result);
    }

    /** Texto "recibidos/esperados (min N)"; con showAbsent agrega las celulas ausentes. */
    private String acksText(Request req, boolean showAbsent) {
        Set<String> all = new TreeSet<>(req.expected);
        all.addAll(req.acks);
        String txt = req.acks.size() + "/" + (all.isEmpty() ? "?" : String.valueOf(all.size()))
                + " (min " + minAck + ")";
        if (showAbsent) {
            Set<String> absent = new TreeSet<>(req.expected);
            absent.removeAll(req.acks);
            if (!absent.isEmpty()) {
                txt += " ausentes: " + String.join(",", absent);
            }
        }
        return txt;
    }

    /** Reenvia los eventos que siguen abiertos (tras una reconexion). */
    private void resendPending() {
        for (Request req : pending.values()) {
            if (req.fase != Fase.FINALIZADO && req.fase != Fase.ABORTADO) {
                dispatch(req, true);
            }
        }
    }

    // ---------------------------------------------------------------------
    // Utilidades de red
    // ---------------------------------------------------------------------

    private boolean send(String message) {
        PrintWriter w = this.out;
        if (w == null || !connected) {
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
