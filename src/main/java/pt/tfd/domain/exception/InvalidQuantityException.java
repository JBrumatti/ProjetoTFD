package pt.tfd.domain.exception;

public class InvalidQuantityException extends TradingException {

    public InvalidQuantityException(long quantity) {
        super("Quantidade inválida: " + quantity);
    }
}
