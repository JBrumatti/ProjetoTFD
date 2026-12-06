package pt.tfd.domain.exception;

import java.math.BigDecimal;

/** Compra cujo custo excede o saldo (I5). */
public class InsufficientFundsException extends TradingException {

    public InsufficientFundsException(long userId, BigDecimal cost, BigDecimal balance) {
        super("Saldo insuficiente na conta " + userId + ": custo " + cost.toPlainString()
                + ", saldo " + balance.toPlainString());
    }
}
