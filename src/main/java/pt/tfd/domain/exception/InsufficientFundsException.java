package pt.tfd.domain.exception;

import java.math.BigDecimal;

// Compra cujo custo excede o saldo (I5).
public class InsufficientFundsException extends TradingException {

    /**
     * Cria a recusa com o custo e o saldo, para a mensagem.
     *
     * @param userId conta
     * @param cost custo da compra
     * @param balance saldo atual
     */
    public InsufficientFundsException(long userId, BigDecimal cost, BigDecimal balance) {
        super("Saldo insuficiente na conta " + userId + ": custo " + cost.toPlainString()
                + ", saldo " + balance.toPlainString());
    }
}
