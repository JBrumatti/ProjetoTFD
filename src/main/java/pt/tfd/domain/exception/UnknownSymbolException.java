package pt.tfd.domain.exception;

public class UnknownSymbolException extends TradingException {

    /**
     * Cria a recusa para um símbolo que não está no catálogo.
     *
     * @param symbol símbolo pedido
     */
    public UnknownSymbolException(String symbol) {
        super("Símbolo desconhecido: " + symbol);
    }
}
