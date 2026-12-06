package pt.tfd.storage;

public class InvalidQuantityException extends TradingException {

    public InvalidQuantityException(long quantity) {
        super("Quantidade inválida: " + quantity);
    }
}
