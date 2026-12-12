package pt.tfd.coordination;

import pt.tfd.routing.PrimaryLocation;

/** Acesso às localizações, liderança e prontidão publicadas na coordenação. */
public interface ReplicaDirectory {

    /** Devolve o endereço de uma réplica ativa. */
    PrimaryLocation location(int shardId, int replicaId);

    /** Devolve o primary atual e a época publicada para o shard. */
    LeadershipRecord leader(int shardId);

    /** Indica se o primary dessa época já sincronizou o backup necessário. */
    boolean leadershipReady(int shardId, long epoch);

    /** Só é verdadeiro quando o módulo de replicação confirmou persistência em duas réplicas. */
    default boolean hasSynchronizedWriteQuorum(int shardId) {
        // Implementações sem confirmação de quórum falham em segurança.
        return false;
    }
}
