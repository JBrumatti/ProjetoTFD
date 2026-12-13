package pt.tfd.storage;

import pt.tfd.domain.model.TradeResult;

// Uma entrada persistida do log do shard: o número de sequência e a operação.
public record SequencedTrade(long sequence, TradeResult result) {

    /**
     * Rejeita sequências abaixo de 1 e operações nulas.
     *
     * @param sequence posição no log, a partir de 1
     * @param result operação
     */
    public SequencedTrade {
        if (sequence < 1 || result == null) {
            throw new IllegalArgumentException("Entrada de log inválida");
        }
    }
}
