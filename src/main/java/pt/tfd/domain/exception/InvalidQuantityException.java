package pt.tfd.domain.exception;

public class InvalidQuantityException extends TradingException {

    /**
     * Cria a recusa para uma quantidade que não é positiva.
     *
     * @param quantity quantidade pedida
     */
    public InvalidQuantityException(long quantity) {
        super("Quantidade inválida: " + quantity);
    }
}
