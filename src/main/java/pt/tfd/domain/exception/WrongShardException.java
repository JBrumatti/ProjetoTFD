package pt.tfd.domain.exception;

/**
 * A conta pertence ao outro shard. Provisório: quando houver encaminhamento, o pedido passa a
 * ser reencaminhado para o primary do shard certo em vez de recusado.
 */
public class WrongShardException extends TradingException {

    public WrongShardException(long userId, int shardId) {
        super("A conta " + userId + " não pertence ao shard " + shardId);
    }
}
