package pt.tfd.storage;

public class UnknownSymbolException extends TradingException {

    public UnknownSymbolException(String symbol) {
        super("Símbolo desconhecido: " + symbol);
    }
}
