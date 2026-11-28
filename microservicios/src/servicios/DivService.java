package servicios;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Microservicio DIV, version 1.0. */
public class DivService extends BaseArithmetic {
    public String serviceName() { return "DIV"; }
    public String contentCode() { return "DIV_REQ"; }
    public String version() { return "1.0"; }
    public String symbol() { return "/"; }

    @Override
    protected BigDecimal apply(BigDecimal a, BigDecimal b) {
        if (b.compareTo(BigDecimal.ZERO) == 0) {
            throw new ArithmeticException("division entre cero");
        }
        return a.divide(b, new MathContext(20, RoundingMode.HALF_UP));
    }
}
