package servicios;

import java.math.BigDecimal;

/** Microservicio RESTA, version 1.0. */
public class RestaService extends BaseArithmetic {
    public String serviceName() { return "RESTA"; }
    public String contentCode() { return "SUB_REQ"; }
    public String version() { return "1.0"; }
    public String symbol() { return "-"; }

    @Override
    protected BigDecimal apply(BigDecimal a, BigDecimal b) {
        return a.subtract(b);
    }
}
