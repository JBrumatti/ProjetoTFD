package pt.tfd.domain.exception;

/**
 * A conta pertence ao outro shard. Com o encaminhamento ({@code pt.tfd.routing}) os pedidos de
 * contas de outro shard são reencaminhados antes de chegarem aqui; esta verificação fica como
 * defesa, para uma réplica nunca alterar contas que não são do seu shard.
 */
public class WrongShardException extends TradingException {

    public WrongShardException(long userId, int shardId) {
        super("A conta " + userId + " não pertence ao shard " + shardId);
    }
}
