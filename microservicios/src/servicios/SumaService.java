package servicios;

import java.math.BigDecimal;

/** Microservicio SUMA, version 1.0. */
public class SumaService extends BaseArithmetic {
    public String serviceName() { return "SUMA"; }
    public String contentCode() { return "SUM_REQ"; }
    public String version() { return "1.0"; }
    public String symbol() { return "+"; }

    @Override
    protected BigDecimal apply(BigDecimal a, BigDecimal b) {
        return a.add(b);
    }
}
