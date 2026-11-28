import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compila los microservicios (microservicios/src) y los empaqueta como .jar en servicios/,
 * junto con servicios/catalogo.properties (clase de entrada y SHA-256 de cada .jar).
 *
 * Funciona igual en Windows, macOS y Linux. Requiere el JDK y el programa base compilado en out/
 * (usa common.Microservice). Desde la carpeta del proyecto:
 *
 *     java -cp out microservicios/ConstruirServicios.java
 *
 * (en Windows: java -cp out microservicios\ConstruirServicios.java, o doble clic en
 * construir_servicios.bat). Los .jar salen siempre iguales para el mismo codigo fuente.
 */
public class ConstruirServicios {

    // servicio, version, clase
    private static final String[][] SERVICIOS = {
            {"SUMA", "1.0", "SumaService"},
            {"SUMA", "2.0", "SumaServiceV2"},
            {"RESTA", "1.0", "RestaService"},
            {"MULT", "1.0", "MultService"},
            {"DIV", "1.0", "DivService"},
    };

    public static void main(String[] args) throws Exception {
        Path out = Paths.get("out");
        if (!Files.isRegularFile(out.resolve("common").resolve("Microservice.class"))) {
            System.err.println("ERROR: compila antes el programa base (carpeta out).");
            System.exit(1);
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            System.err.println("ERROR: se necesita un JDK (no basta el JRE).");
            System.exit(1);
        }

        Path tmp = Files.createTempDirectory("ads_servicios");
        try {
            List<String> fuentes;
            try (Stream<Path> s = Files.list(Paths.get("microservicios", "src", "servicios"))) {
                fuentes = s.filter(p -> p.toString().endsWith(".java")).map(Path::toString)
                        .collect(Collectors.toList());
            }
            List<String> cmd = new ArrayList<>(Arrays.asList("-cp", "out", "-d", tmp.toString()));
            cmd.addAll(fuentes);
            if (javac.run(null, null, null, cmd.toArray(new String[0])) != 0) {
                System.err.println("ERROR de compilacion de los microservicios.");
                System.exit(1);
            }

            Path dir = Paths.get("servicios");
            Files.createDirectories(dir);
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    String n = p.getFileName().toString();
                    if (n.endsWith(".jar") || n.equals("catalogo.properties")) {
                        Files.delete(p);
                    }
                }
            }

            StringBuilder cat = new StringBuilder("# Catalogo de microservicios (generado por ConstruirServicios.java)\n");
            List<String> yaConDefault = new ArrayList<>();
            for (String[] sv : SERVICIOS) {
                String svc = sv[0];
                String ver = sv[1];
                String clase = sv[2];
                Path jar = dir.resolve(svc + "-" + ver + ".jar");
                empaquetar(jar, tmp, "servicios/BaseArithmetic.class", "servicios/" + clase + ".class");
                cat.append(svc).append('-').append(ver).append(".class=servicios.").append(clase).append('\n');
                cat.append(svc).append('-').append(ver).append(".sha256=").append(sha256(jar)).append('\n');
                if (!yaConDefault.contains(svc)) {
                    cat.append(svc).append(".default=").append(ver).append('\n');
                    yaConDefault.add(svc);
                }
                System.out.println("  " + jar.toString().replace('\\', '/'));
            }
            Files.write(dir.resolve("catalogo.properties"), cat.toString().getBytes("UTF-8"));
            System.out.println("Catalogo: servicios/catalogo.properties");
        } finally {
            try (Stream<Path> s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** Crea el .jar con fecha fija en las entradas, para que el SHA-256 sea reproducible. */
    private static void empaquetar(Path jar, Path base, String... entradas) throws IOException {
        try (OutputStream o = Files.newOutputStream(jar); JarOutputStream j = new JarOutputStream(o)) {
            for (String e : entradas) {
                JarEntry je = new JarEntry(e);
                je.setTime(0L);
                j.putNextEntry(je);
                j.write(Files.readAllBytes(base.resolve(e)));
                j.closeEntry();
            }
        }
    }

    private static String sha256(Path f) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f));
        StringBuilder sb = new StringBuilder();
        for (byte b : h) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
