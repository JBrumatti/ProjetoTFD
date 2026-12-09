package pt.tfd.storage;

import pt.tfd.domain.model.TradeResult;

/** Uma entrada persistida do log global do shard. */
public record SequencedTrade(long sequence, TradeResult result) {

    public SequencedTrade {
        if (sequence < 1 || result == null) {
            throw new IllegalArgumentException("Entrada de log inválida");
        }
    }
}
