package servicios;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Microservicio SUMA, version 2.0. Sirve para demostrar la modificacion de un servicio:
 * suma igual que la 1.0 pero siempre devuelve el resultado con 2 decimales (5 + 3 = 8.00).
 */
public class SumaServiceV2 extends BaseArithmetic {
    public String serviceName() { return "SUMA"; }
    public String contentCode() { return "SUM_REQ"; }
    public String version() { return "2.0"; }
    public String symbol() { return "+"; }

    @Override
    protected BigDecimal apply(BigDecimal a, BigDecimal b) {
        return a.add(b);
    }

    @Override
    protected String format(BigDecimal r) {
        return r.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
