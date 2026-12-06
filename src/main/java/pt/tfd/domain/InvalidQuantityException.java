package pt.tfd.domain;

public class InvalidQuantityException extends TradingException {

    public InvalidQuantityException(long quantity) {
        super("Quantidade inválida: " + quantity);
    }
}
