package pt.tfd.domain.exception;

// Pedido recusado pela aplicação. Cada subclasse é um erro distinto da API (I20).
// Uma recusa não altera o estado nem fica registada pelo requestId.
public abstract class TradingException extends RuntimeException {

    /**
     * Cria a recusa com a mensagem que segue para o cliente.
     *
     * @param message mensagem legível
     */
    protected TradingException(String message) {
        super(message);
    }
}
