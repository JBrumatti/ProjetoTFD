package pt.tfd.domain.exception;

// A conta pertence ao outro shard. O encaminhamento já reencaminha esses pedidos antes de
// chegarem aqui; esta verificação é uma defesa, para uma réplica nunca alterar contas de outro shard.
public class WrongShardException extends TradingException {

    /**
     * Cria a recusa para uma conta que não é deste shard.
     *
     * @param userId conta
     * @param shardId shard desta réplica
     */
    public WrongShardException(long userId, int shardId) {
        super("A conta " + userId + " não pertence ao shard " + shardId);
    }
}
