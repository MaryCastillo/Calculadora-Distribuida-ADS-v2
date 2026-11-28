package common;

/**
 * Contrato de un microservicio (gen activo) de la arquitectura ADS.
 *
 * La logica de negocio de una celula NO vive en el programa base: se empaqueta en un
 * .jar dentro de la carpeta servicios/ y la celula la carga en memoria en tiempo de
 * ejecucion (ver server.ServiceRegistry). Esta interfaz es lo unico que el programa
 * base conoce de un servicio.
 */
public interface Microservice {

    /** Nombre del servicio: SUMA, RESTA, MULT, DIV... */
    String serviceName();

    /** Codigo de Contenido de solicitud que atiende (SUM_REQ, SUB_REQ, ...). */
    String contentCode();

    /** Version del microservicio (1.0, 2.0, ...). */
    String version();

    /** Simbolo con el que se muestra la expresion (+, -, *, /). */
    String symbol();

    /** Ejecuta el servicio. Devuelve el resultado o un texto que empieza por "ERROR:". */
    String execute(String a, String b);
}
