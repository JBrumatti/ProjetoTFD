package pt.tfd.domain.exception;

// Venda de mais ações do que as detidas (I5).
public class InsufficientSharesException extends TradingException {

    /**
     * Cria a recusa com as quantidades pedida e detida, para a mensagem.
     *
     * @param userId conta
     * @param symbol ação
     * @param requested quantidade a vender
     * @param held quantidade detida
     */
    public InsufficientSharesException(long userId, String symbol, long requested, long held) {
        super("Posição insuficiente na conta " + userId + ": pedidas " + requested + " " + symbol
                + ", detidas " + held);
    }
}
