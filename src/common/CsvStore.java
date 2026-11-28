package common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Persistencia sencilla en un archivo CSV.
 *
 * Es segura para uso concurrente (los metodos que escriben estan sincronizados),
 * de modo que varios hilos del servidor o del cliente puedan registrar filas
 * sin corromper el archivo.
 */
public final class CsvStore {

    private final Path file;
    private final Object lock = new Object();
    private final java.util.concurrent.BlockingQueue<String> queue =
            new java.util.concurrent.LinkedBlockingQueue<>();
    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * @param fileName nombre del archivo CSV (se crea si no existe).
     * @param header   cabecera CSV (sin salto de linea).
     */
    public CsvStore(String fileName, String header) {
        this.file = Paths.get(fileName);
        try {
            if (Files.notExists(file)) {
                Files.write(file, (header + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            }
        } catch (IOException e) {
            System.err.println("No se pudo crear el archivo CSV '" + fileName + "': " + e.getMessage());
        }
        // Hilo escritor (demonio) y vaciado final al cerrar el proceso (p.ej. Ctrl+C).
        Thread writer = new Thread(this::writerLoop, "csv-writer-" + fileName);
        writer.setDaemon(true);
        writer.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            java.util.List<String> rest = new java.util.ArrayList<>();
            queue.drainTo(rest);
            flushQueue(rest);
        }));
    }

    /** Marca de tiempo actual con formato legible. */
    public static String now() {
        return LocalDateTime.now().format(TS);
    }

    /** Escapa un campo para CSV (comillas dobles si contiene coma, comillas o salto de linea). */
    public static String esc(String field) {
        if (field == null) {
            return "";
        }
        boolean needsQuotes = field.contains(",") || field.contains("\"")
                || field.contains("\n") || field.contains("\r");
        String out = field.replace("\"", "\"\"");
        return needsQuotes ? "\"" + out + "\"" : out;
    }

    /** Agrega una fila al CSV. Los valores se escapan automaticamente. */
    public void append(String... values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(esc(values[i]));
        }
        sb.append(System.lineSeparator());
        // Escritura ASINCRONA: el hilo que atiende el mensaje solo encola la fila; un hilo
        // aparte la escribe en lotes. Asi la latencia del Campo de Datos no depende de la
        // velocidad del disco (cada escritura puede tardar ~25 ms con un antivirus activo).
        queue.add(sb.toString());
    }

    /** Escribe en el archivo todo lo que haya en cola (un solo acceso a disco por lote). */
    private void flushQueue(java.util.List<String> batch) {
        if (batch.isEmpty()) {
            return;
        }
        StringBuilder all = new StringBuilder();
        for (String s : batch) {
            all.append(s);
        }
        synchronized (lock) {
            try {
                Files.write(file, all.toString().getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                System.err.println("No se pudo escribir en el CSV: " + e.getMessage());
            }
        }
        batch.clear();
    }

    private void writerLoop() {
        java.util.List<String> batch = new java.util.ArrayList<>();
        while (true) {
            try {
                batch.add(queue.take());       // espera la primera fila
                queue.drainTo(batch);           // y toma todas las que ya esten en cola
                flushQueue(batch);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    public String path() {
        return file.toAbsolutePath().toString();
    }
}
