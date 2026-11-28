package servicios;

import java.math.BigDecimal;

/** Microservicio MULT, version 1.0. */
public class MultService extends BaseArithmetic {
    public String serviceName() { return "MULT"; }
    public String contentCode() { return "MUL_REQ"; }
    public String version() { return "1.0"; }
    public String symbol() { return "*"; }

    @Override
    protected BigDecimal apply(BigDecimal a, BigDecimal b) {
        return a.multiply(b);
    }
}
