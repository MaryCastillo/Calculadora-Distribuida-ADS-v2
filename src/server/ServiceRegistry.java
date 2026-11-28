package server;

import common.Microservice;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registro de microservicios activos de UNA celula (sus "genes activos").
 *
 * Ciclo de vida de un microservicio:
 *   1. LOCALIZAR  busca servicios/&lt;SERVICIO&gt;-&lt;version&gt;.jar en disco.
 *   2. VALIDAR    compara el SHA-256 del jar con servicios/catalogo.properties y comprueba
 *                 que la clase implemente common.Microservice con el nombre y version esperados.
 *   3. CARGAR     crea un URLClassLoader propio por servicio y carga la clase desde disco a memoria.
 *   4. ACTIVAR    la registra en el mapa codigoDeContenido -&gt; Microservice.
 *   5. DESCARGAR  la quita del mapa y cierra su ClassLoader (el jar queda libre en disco).
 *
 * El programa base no contiene la logica de ningun servicio: solo conoce la interfaz.
 */
public class ServiceRegistry {

    /** Resultado de una operacion de alta/baja/modificacion. */
    public static final class Result {
        public final boolean ok;
        public final String detail;

        Result(boolean ok, String detail) {
            this.ok = ok;
            this.detail = detail;
        }
    }

    private static final class Loaded {
        final Microservice impl;
        final URLClassLoader loader;
        final Path jar;

        Loaded(Microservice impl, URLClassLoader loader, Path jar) {
            this.impl = impl;
            this.loader = loader;
            this.jar = jar;
        }
    }

    private final Path dir;
    /** nombre de servicio -> servicio cargado. */
    private final Map<String, Loaded> byService = new ConcurrentHashMap<>();

    public ServiceRegistry(Path dir) {
        this.dir = dir;
    }

    /** Carpeta de servicios: propiedad -Dads.servicios o "servicios" junto al directorio actual. */
    public static ServiceRegistry defaultRegistry() {
        return new ServiceRegistry(Paths.get(System.getProperty("ads.servicios", "servicios")));
    }

    public Path dir() {
        return dir;
    }

    // -----------------------------------------------------------------------
    // Consultas
    // -----------------------------------------------------------------------

    /** Microservicio activo que atiende un Codigo de Contenido, o null. */
    public Microservice byContentCode(String cc) {
        if (cc == null) {
            return null;
        }
        for (Loaded l : byService.values()) {
            if (cc.equals(l.impl.contentCode())) {
                return l.impl;
            }
        }
        return null;
    }

    /** Servicios activos: nombre -> version (ordenado). */
    public Map<String, String> activeVersions() {
        Map<String, String> m = new TreeMap<>();
        for (Map.Entry<String, Loaded> e : byService.entrySet()) {
            m.put(e.getKey(), e.getValue().impl.version());
        }
        return m;
    }

    // -----------------------------------------------------------------------
    // Alta / baja / modificacion
    // -----------------------------------------------------------------------

    /** Alta: carga un servicio que aun no esta activo. version vacia = la del catalogo. */
    public synchronized Result install(String service, String version) {
        if (byService.containsKey(service)) {
            return new Result(false, service + " ya esta activo (v"
                    + byService.get(service).impl.version() + "); use UPDATE para cambiarlo");
        }
        try {
            Loaded l = locateValidateLoad(service, version);
            byService.put(service, l);
            return new Result(true, "cargado " + l.jar.getFileName() + " -> memoria, activo v"
                    + l.impl.version());
        } catch (Exception e) {
            return new Result(false, e.getMessage());
        }
    }

    /** Baja: descarga el servicio; la celula deja de atender su Codigo de Contenido. */
    public synchronized Result remove(String service) {
        Loaded l = byService.remove(service);
        if (l == null) {
            return new Result(false, service + " no esta activo");
        }
        close(l);
        return new Result(true, "descargado " + service + " v" + l.impl.version());
    }

    /**
     * Modificacion: carga y valida la nueva version ANTES de retirar la anterior, de modo
     * que si falla la nueva la celula conserva la version vigente (sin perder servicio).
     */
    public synchronized Result update(String service, String version) {
        Loaded old = byService.get(service);
        if (old == null) {
            return new Result(false, service + " no esta activo; use INSTALL");
        }
        try {
            Loaded fresh = locateValidateLoad(service, version);
            if (fresh.impl.version().equals(old.impl.version())) {
                close(fresh);
                return new Result(false, service + " ya esta en la version " + old.impl.version());
            }
            byService.put(service, fresh);
            close(old);
            return new Result(true, "sustituido v" + old.impl.version() + " -> v" + fresh.impl.version());
        } catch (Exception e) {
            return new Result(false, e.getMessage() + " (se conserva v" + old.impl.version() + ")");
        }
    }

    /** Descarga todos los servicios (cierre de la celula). */
    public synchronized void unloadAll() {
        for (Loaded l : byService.values()) {
            close(l);
        }
        byService.clear();
    }

    // -----------------------------------------------------------------------
    // Localizar, validar, cargar
    // -----------------------------------------------------------------------

    private Loaded locateValidateLoad(String service, String version) throws Exception {
        Properties catalog = new Properties();
        Path catPath = dir.resolve("catalogo.properties");
        if (!Files.isRegularFile(catPath)) {
            throw new IllegalStateException("no existe " + catPath);
        }
        try (InputStream in = Files.newInputStream(catPath)) {
            catalog.load(in);
        }

        // 1) LOCALIZAR
        String ver = (version == null || version.isEmpty())
                ? catalog.getProperty(service + ".default") : version;
        if (ver == null) {
            throw new IllegalStateException("servicio " + service + " no figura en el catalogo");
        }
        String key = service + "-" + ver;
        Path jar = dir.resolve(key + ".jar");
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("no existe el archivo " + jar);
        }

        // 2) VALIDAR integridad (SHA-256) y declaracion en el catalogo
        String expected = catalog.getProperty(key + ".sha256");
        String className = catalog.getProperty(key + ".class");
        if (expected == null || className == null) {
            throw new IllegalStateException(key + " no esta en el catalogo");
        }
        String actual = sha256(jar);
        if (!actual.equalsIgnoreCase(expected.trim())) {
            throw new SecurityException("SHA-256 no coincide para " + jar.getFileName()
                    + " (jar alterado o catalogo desactualizado)");
        }

        // 3) CARGAR desde disco a memoria con un ClassLoader propio
        URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                ServiceRegistry.class.getClassLoader());
        try {
            Class<?> c = Class.forName(className.trim(), true, loader);
            if (!Microservice.class.isAssignableFrom(c)) {
                throw new IllegalStateException(className + " no implementa common.Microservice");
            }
            Microservice impl = (Microservice) c.getDeclaredConstructor().newInstance();
            if (!service.equals(impl.serviceName()) || !ver.equals(impl.version())) {
                throw new IllegalStateException("el jar declara " + impl.serviceName() + " v"
                        + impl.version() + " pero se esperaba " + service + " v" + ver);
            }
            return new Loaded(impl, loader, jar);
        } catch (Exception | LinkageError e) {
            try {
                loader.close();
            } catch (IOException ignored) {
            }
            if (e instanceof RuntimeException) {
                throw (RuntimeException) e;
            }
            throw new IllegalStateException("no se pudo cargar " + className + ": " + e, e);
        }
    }

    private static void close(Loaded l) {
        try {
            l.loader.close();
        } catch (IOException ignored) {
        }
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(Files.readAllBytes(file));
        StringBuilder sb = new StringBuilder();
        for (byte b : hash) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
