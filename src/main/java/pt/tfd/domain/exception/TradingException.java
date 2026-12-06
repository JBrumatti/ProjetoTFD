package pt.tfd.domain.exception;

/**
 * Pedido recusado pela aplicação. Cada subclasse corresponde a um erro distinto da API (I20).
 * Uma recusa não altera o estado nem fica registada pelo {@code requestId}.
 */
public abstract class TradingException extends RuntimeException {

    protected TradingException(String message) {
        super(message);
    }
}
