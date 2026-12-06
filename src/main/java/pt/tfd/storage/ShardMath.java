package pt.tfd.storage;

/** Atribuição de contas a shards: {@code shardId = userId mod 2}. */
public final class ShardMath {

    public static final int SHARD_COUNT = 2;

    private ShardMath() {
    }

    public static int shardOf(long userId) {
        return (int) Math.floorMod(userId, SHARD_COUNT);
    }
}
