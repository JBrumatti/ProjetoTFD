package pt.tfd.domain.exception;

public class UnknownSymbolException extends TradingException {

    public UnknownSymbolException(String symbol) {
        super("Símbolo desconhecido: " + symbol);
    }
}
