package pt.tfd.routing;

import java.net.URI;

/**
 * Onde está, na visão desta réplica, o primary de um shard.
 *
 * <p>É só uma indicação para encaminhar o pedido: pode estar desatualizada. Quem garante que
 * um líder antigo não confirma escritas é o próprio primary (I9, I10, I11), não o encaminhamento
 * (I21).
 *
 * @param shardId   shard
 * @param replicaId identificador da réplica que é primary, dentro do shard
 * @param httpUrl   endereço base da API REST dessa réplica (ex.: {@code http://shard0-r1:8080})
 * @param epoch     época publicada pelo ZooKeeper (0 no modo estático)
 */
public record PrimaryLocation(int shardId, int replicaId, URI httpUrl, long epoch) {

    public PrimaryLocation(int shardId, int replicaId, URI httpUrl) {
        this(shardId, replicaId, httpUrl, 0);
    }
}
