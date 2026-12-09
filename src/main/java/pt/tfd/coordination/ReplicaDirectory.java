package pt.tfd.coordination;

import pt.tfd.routing.PrimaryLocation;

/** Localizações temporárias publicadas pelas réplicas no ZooKeeper. */
public interface ReplicaDirectory {

    PrimaryLocation location(int shardId, int replicaId);

    LeadershipRecord leader(int shardId);

    boolean leadershipReady(int shardId, long epoch);

    /** Só é verdadeiro quando o módulo de replicação confirmou persistência em duas réplicas. */
    default boolean hasSynchronizedWriteQuorum(int shardId) {
        return false;
    }
}
