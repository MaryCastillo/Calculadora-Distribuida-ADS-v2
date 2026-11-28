package server;

import common.Protocol;

import java.util.Collections;

/**
 * Atajo de arranque compatible con los scripts anteriores: levanta una {@link Cell} e
 * instala en ella, desde disco, el microservicio indicado. Ya NO contiene la logica de
 * ninguna operacion (esa vive en los .jar de la carpeta servicios/).
 *
 * Uso:
 *   java server.CalculationServer &lt;serverId&gt; &lt;SUMA|RESTA|MULT|DIV&gt; [host] [puerto]
 */
public class CalculationServer {

    public static void main(String[] args) {
        if (args.length < 2) {
            System.out.println("Uso: java server.CalculationServer <serverId> <SUMA|RESTA|MULT|DIV> [host] [puerto]");
            return;
        }
        String serverId = args[0];
        String service = args[1].toUpperCase();
        if (Protocol.reqCodeForService(service) == null) {
            System.err.println("Servicio invalido: " + service + " (use SUMA, RESTA, MULT o DIV)");
            return;
        }
        String host = args.length >= 3 ? args[2] : "localhost";
        int port = 6001;
        if (args.length >= 4) {
            try {
                port = Integer.parseInt(args[3]);
            } catch (NumberFormatException e) {
                System.err.println("Puerto invalido, usando 6001.");
            }
        }
        new Cell(serverId, host, port, ServiceRegistry.defaultRegistry())
                .start(Collections.singletonList(service));
    }
}
