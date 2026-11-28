package servicios;

import common.Microservice;

import java.math.BigDecimal;

/**
 * Base comun de los microservicios aritmeticos: valida y convierte los operandos.
 * Se empaqueta dentro de cada .jar de servicio (no forma parte del programa base).
 */
public abstract class BaseArithmetic implements Microservice {

    /** Operacion concreta. Puede lanzar ArithmeticException. */
    protected abstract BigDecimal apply(BigDecimal a, BigDecimal b);

    /** Formato del resultado; las versiones pueden sustituirlo. */
    protected String format(BigDecimal r) {
        return r.stripTrailingZeros().toPlainString();
    }

    @Override
    public String execute(String op1, String op2) {
        BigDecimal a;
        BigDecimal b;
        try {
            a = new BigDecimal(op1.trim());
            b = new BigDecimal(op2.trim());
        } catch (NumberFormatException | NullPointerException e) {
            return "ERROR: operando no numerico";
        }
        try {
            return format(apply(a, b));
        } catch (ArithmeticException e) {
            return "ERROR: " + e.getMessage();
        }
    }
}
