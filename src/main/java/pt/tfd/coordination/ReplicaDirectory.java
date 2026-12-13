package pt.tfd.coordination;

import pt.tfd.routing.PrimaryLocation;

// Localizações, liderança e prontidão publicadas na coordenação.
public interface ReplicaDirectory {

    /**
     * Devolve o endereço de uma réplica registada como viva.
     *
     * @param shardId shard
     * @param replicaId réplica
     */
    PrimaryLocation location(int shardId, int replicaId);

    /**
     * Devolve o primary atual e a época do shard.
     *
     * @param shardId shard
     */
    LeadershipRecord leader(int shardId);

    /**
     * Diz se o primary dessa época já tem os backups em dia (I13).
     *
     * @param shardId shard
     * @param epoch época do primary
     */
    boolean leadershipReady(int shardId, long epoch);

    /**
     * Diz se há pelo menos um backup registado como vivo, condição para aceitar escritas (questão
     * 1). Por omissão diz que não, para falhar em segurança.
     *
     * @param shardId shard
     */
    default boolean hasSynchronizedWriteQuorum(int shardId) {
        return false;
    }
}
