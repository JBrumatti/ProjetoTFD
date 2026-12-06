package pt.tfd.domain.exception;

/** Venda de mais ações do que as detidas (I5). */
public class InsufficientSharesException extends TradingException {

    public InsufficientSharesException(long userId, String symbol, long requested, long held) {
        super("Posição insuficiente na conta " + userId + ": pedidas " + requested + " " + symbol
                + ", detidas " + held);
    }
}
