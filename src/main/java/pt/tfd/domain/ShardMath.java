package pt.tfd.domain;

// Atribuição de contas a shards: shardId = userId mod 2.
public final class ShardMath {

    public static final int SHARD_COUNT = 2;

    private ShardMath() {
    }

    /**
     * Devolve o shard da conta.
     *
     * @param userId conta
     */
    public static int shardOf(long userId) {
        return (int) Math.floorMod(userId, SHARD_COUNT);
    }
}
