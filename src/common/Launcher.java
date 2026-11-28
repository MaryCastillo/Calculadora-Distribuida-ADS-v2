package common;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Lanza un componente del sistema (nodo o celula) como un proceso Java independiente,
 * con la misma JVM y classpath que el proceso actual, y su salida en logs/&lt;nombre&gt;.log.
 * Registra el pid en .pids (si existe) para que detener.sh tambien lo cierre.
 */
public final class Launcher {

    private Launcher() {
    }

    /** Devuelve el pid del proceso lanzado. */
    public static long launch(String logName, List<String> jvmProps, String mainClass,
                              List<String> args) throws IOException {
        File logs = new File("logs");
        logs.mkdirs();
        List<String> cmd = new ArrayList<>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(jvmProps);
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(mainClass);
        cmd.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(logs, logName + ".log"));
        Process p = pb.start();
        Path pids = Paths.get(".pids");
        if (Files.exists(pids)) {
            Files.write(pids, (p.pid() + System.lineSeparator()).getBytes(), StandardOpenOption.APPEND);
        }
        return p.pid();
    }
}
