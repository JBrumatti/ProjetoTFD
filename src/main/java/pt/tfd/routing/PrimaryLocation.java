package pt.tfd.routing;

import java.net.URI;

// Onde está, na visão desta réplica, o primary de um shard: réplica, endereço da API REST e
// época publicada pelo ZooKeeper (0 sem coordenação).
//
// É só uma indicação para encaminhar e pode estar desatualizada. Quem garante que um líder antigo
// não confirma escritas é o próprio primary (I9, I10, I11), não o encaminhamento (I21).
public record PrimaryLocation(int shardId, int replicaId, URI httpUrl, long epoch) {

    /**
     * Cria a localização com época 0, usada sem coordenação.
     *
     * @param shardId shard
     * @param replicaId réplica que é primary
     * @param httpUrl endereço da API REST dessa réplica
     */
    public PrimaryLocation(int shardId, int replicaId, URI httpUrl) {
        this(shardId, replicaId, httpUrl, 0);
    }
}
