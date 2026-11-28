package manager;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Gestor de Servicios: interfaz administrativa para dar de alta, baja y modificar los
 * microservicios (genes activos) de las celulas, consultando la topologia en vivo.
 *
 * Uso: java manager.ServiceManager [host] [puerto]     (por defecto localhost 6001)
 */
public class ServiceManager {

    private final ManagerCore core;

    private JFrame frame;
    private JTextField endpointField;
    private JLabel statusLabel;
    private DefaultTableModel nodesModel;
    private DefaultTableModel cellsModel;
    private JTable nodesTable;
    private JTable cellsTable;
    private JComboBox<String> serviceBox;
    private JComboBox<String> versionBox;
    private JTextArea logArea;

    public ServiceManager(ManagerCore core) {
        this.core = core;
    }

    public static void main(String[] args) {
        String host = args.length >= 1 ? args[0] : "localhost";
        int port = 6001;
        if (args.length >= 2) {
            try {
                port = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                System.err.println("Puerto invalido, usando 6001.");
            }
        }
        final ManagerCore core = new ManagerCore("M-" + Long.toString(System.nanoTime() % 10000), host, port);
        final ServiceManager ui = new ServiceManager(core);
        SwingUtilities.invokeLater(() -> {
            ui.build();
            core.setLogSink(ui::log);
            core.connectTo(core.endpoint().split(":")[0], Integer.parseInt(core.endpoint().split(":")[1]));
            new Timer(1000, e -> ui.refresh()).start();
            // Opcional (para documentar): -Dads.captura=archivo.png guarda la ventana a los N segundos.
            String shot = System.getProperty("ads.captura");
            if (shot != null) {
                Timer t = new Timer(Integer.getInteger("ads.captura.seg", 8) * 1000, e -> ui.saveShot(shot));
                t.setRepeats(false);
                t.start();
            }
        });
    }

    private void build() {
        frame = new JFrame("Gestor de Servicios - ADS");
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout(6, 6));

        // --- Barra superior: conexion ---
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("Nodo (host:puerto):"));
        endpointField = new JTextField(core.endpoint(), 14);
        top.add(endpointField);
        JButton connect = new JButton("Conectar");
        connect.addActionListener(e -> {
            String[] hp = endpointField.getText().trim().split(":");
            try {
                core.connectTo(hp[0], Integer.parseInt(hp[1]));
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(frame, "Use el formato host:puerto (p.ej. localhost:6001)");
            }
        });
        top.add(connect);
        statusLabel = new JLabel(" ");
        top.add(statusLabel);
        frame.add(top, BorderLayout.NORTH);

        // --- Centro: topologia ---
        nodesModel = new DefaultTableModel(
                new Object[]{"Nodo", "Puerto", "Nodos vecinos", "Celulas conectadas"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        nodesTable = new JTable(nodesModel);
        nodesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane nodesScroll = new JScrollPane(nodesTable);
        nodesScroll.setBorder(BorderFactory.createTitledBorder("Nodos disponibles (Campo de Datos)"));

        cellsModel = new DefaultTableModel(
                new Object[]{"Celula", "Rol", "Nodo", "Servicios activos", "Generacion"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        cellsTable = new JTable(cellsModel);
        cellsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane cellsScroll = new JScrollPane(cellsTable);
        cellsScroll.setBorder(BorderFactory.createTitledBorder("Celulas conectadas y servicios activos"));
        cellsScroll.setPreferredSize(new Dimension(760, 260));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, nodesScroll, cellsScroll);
        split.setResizeWeight(0.3);
        frame.add(split, BorderLayout.CENTER);

        // --- Panel inferior: acciones y bitacora ---
        JPanel bottom = new JPanel(new BorderLayout(4, 4));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.setBorder(BorderFactory.createTitledBorder("Acciones sobre la celula seleccionada"));
        serviceBox = new JComboBox<>();
        versionBox = new JComboBox<>();
        serviceBox.addActionListener(e -> reloadVersions());
        actions.add(new JLabel("Servicio:"));
        actions.add(serviceBox);
        actions.add(new JLabel("Version:"));
        actions.add(versionBox);
        actions.add(button("Alta (instalar)", this::onInstall));
        actions.add(button("Baja (retirar)", this::onRemove));
        actions.add(button("Modificar (sustituir)", this::onUpdate));

        JPanel topoActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        topoActions.setBorder(BorderFactory.createTitledBorder("Topologia y pruebas de falla"));
        topoActions.add(button("Nueva celula vacia (en el nodo elegido)", this::onNewCell));
        topoActions.add(button("Nuevo nodo", this::onNewNode));
        topoActions.add(button("Simular falla de celula", this::onKillCell));
        topoActions.add(button("Simular caida de nodo", this::onKillNode));

        JPanel controls = new JPanel(new BorderLayout());
        controls.add(actions, BorderLayout.NORTH);
        controls.add(topoActions, BorderLayout.SOUTH);
        bottom.add(controls, BorderLayout.NORTH);

        logArea = new JTextArea(8, 60);
        logArea.setEditable(false);
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Bitacora del gestor"));
        bottom.add(logScroll, BorderLayout.CENTER);
        frame.add(bottom, BorderLayout.SOUTH);

        reloadServices();
        frame.pack();
        frame.setLocationByPlatform(true);
        frame.setVisible(true);
    }

    private void saveShot(String file) {
        try {
            java.awt.Container c = frame.getContentPane();
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                    c.getWidth(), c.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            c.paint(g);
            g.dispose();
            javax.imageio.ImageIO.write(img, "png", new java.io.File(file));
            log("Captura guardada en " + file);
        } catch (IOException | RuntimeException e) {
            log("No se pudo guardar la captura: " + e.getMessage());
        }
    }

    private JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    // -----------------------------------------------------------------------
    // Acciones
    // -----------------------------------------------------------------------

    private void onInstall() {
        String cell = selectedCell();
        String svc = (String) serviceBox.getSelectedItem();
        if (cell != null && svc != null) {
            core.install(cell, svc, (String) versionBox.getSelectedItem());
        }
    }

    private void onRemove() {
        String cell = selectedCell();
        String svc = (String) serviceBox.getSelectedItem();
        if (cell != null && svc != null) {
            core.remove(cell, svc);
        }
    }

    private void onUpdate() {
        String cell = selectedCell();
        String svc = (String) serviceBox.getSelectedItem();
        if (cell != null && svc != null) {
            core.update(cell, svc, (String) versionBox.getSelectedItem());
        }
    }

    private void onKillCell() {
        String cell = selectedCell();
        if (cell != null && confirm("Se detendra de golpe la celula " + cell + " (falla simulada).")) {
            core.killCell(cell);
        }
    }

    private void onKillNode() {
        int r = nodesTable.getSelectedRow();
        if (r < 0) {
            log("Seleccione un nodo en la tabla de nodos.");
            return;
        }
        String node = (String) nodesModel.getValueAt(r, 0);
        if (confirm("Se detendra de golpe el nodo " + node + " (caida simulada).")) {
            core.killNode(node);
        }
    }

    private void onNewCell() {
        int r = nodesTable.getSelectedRow();
        if (r < 0) {
            log("Seleccione primero el nodo donde se conectara la nueva celula.");
            return;
        }
        try {
            core.spawnEmptyCell((Integer) nodesModel.getValueAt(r, 1));
        } catch (IOException e) {
            log("No se pudo lanzar la celula: " + e.getMessage());
        }
    }

    private void onNewNode() {
        try {
            core.spawnNode();
        } catch (IOException e) {
            log("No se pudo lanzar el nodo: " + e.getMessage());
        }
    }

    private boolean confirm(String text) {
        return JOptionPane.showConfirmDialog(frame, text + "\n¿Continuar?", "Confirmar",
                JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    /** Id de la celula seleccionada, o null (con aviso en la bitacora). */
    private String selectedCell() {
        int r = cellsTable.getSelectedRow();
        if (r < 0) {
            log("Seleccione una celula en la tabla.");
            return null;
        }
        return (String) cellsModel.getValueAt(r, 0);
    }

    // -----------------------------------------------------------------------
    // Refresco de topologia y catalogo
    // -----------------------------------------------------------------------

    private void reloadServices() {
        serviceBox.removeAllItems();
        for (String s : core.catalog().keySet()) {
            serviceBox.addItem(s);
        }
        reloadVersions();
    }

    private void reloadVersions() {
        versionBox.removeAllItems();
        String svc = (String) serviceBox.getSelectedItem();
        if (svc != null) {
            List<String> v = core.catalog().get(svc);
            if (v != null) {
                for (String s : v) {
                    versionBox.addItem(s);
                }
            }
        }
    }

    private void refresh() {
        statusLabel.setText(core.isConnected() ? "  Conectado a " + core.endpoint()
                : "  SIN CONEXION con " + core.endpoint());

        String selCell = selectedValue(cellsTable, cellsModel);
        String selNode = selectedValue(nodesTable, nodesModel);

        nodesModel.setRowCount(0);
        for (ManagerCore.NodeInfo n : core.nodes()) {
            nodesModel.addRow(new Object[]{n.id, n.port, n.peers, n.cells});
        }
        cellsModel.setRowCount(0);
        for (ManagerCore.CellInfo c : core.cells()) {
            StringBuilder sv = new StringBuilder();
            for (Map.Entry<String, String> e : c.services.entrySet()) {
                sv.append(sv.length() > 0 ? ", " : "").append(e.getKey()).append(" v").append(e.getValue());
            }
            cellsModel.addRow(new Object[]{c.id, c.role, c.node,
                    sv.length() == 0 ? "(ninguno)" : sv.toString(), c.gen == 0 ? "original" : "clon " + c.gen});
        }
        reselect(nodesTable, nodesModel, selNode);
        reselect(cellsTable, cellsModel, selCell);
    }

    private static String selectedValue(JTable t, DefaultTableModel m) {
        int r = t.getSelectedRow();
        return r < 0 || r >= m.getRowCount() ? null : (String) m.getValueAt(r, 0);
    }

    private static void reselect(JTable t, DefaultTableModel m, String id) {
        if (id == null) {
            return;
        }
        for (int i = 0; i < m.getRowCount(); i++) {
            if (id.equals(m.getValueAt(i, 0))) {
                t.setRowSelectionInterval(i, i);
                return;
            }
        }
    }

    private void log(String text) {
        final String line = new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + text + "\n";
        SwingUtilities.invokeLater(() -> {
            if (logArea != null) {
                logArea.append(line);
                logArea.setCaretPosition(logArea.getDocument().getLength());
            }
        });
    }
}
