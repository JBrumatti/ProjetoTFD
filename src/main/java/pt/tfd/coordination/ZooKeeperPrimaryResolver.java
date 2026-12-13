package pt.tfd.coordination;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.routing.PrimaryLocation;
import pt.tfd.routing.PrimaryResolver;

// Descobre o primary através do ZooKeeper e confirma, antes de cada escrita, que esta réplica ainda pode escrever.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public final class ZooKeeperPrimaryResolver implements PrimaryResolver {

    private final ReplicaDirectory replicas;
    private final ReplicaProperties localReplica;

    /**
     * Cria o resolvedor.
     *
     * @param replicas diretório ZooKeeper
     * @param localReplica identificação desta réplica
     */
    public ZooKeeperPrimaryResolver(ReplicaDirectory replicas, ReplicaProperties localReplica) {
        this.replicas = replicas;
        this.localReplica = localReplica;
    }

    /**
     * Devolve o primary publicado, mas só se a sua época já estiver pronta (I13). Lança
     * ShardUnavailableException se não estiver, ou se o endereço não é conhecido.
     *
     * @param shardId shard
     */
    @Override
    public PrimaryLocation primaryOf(int shardId) {
        LeadershipRecord leader = replicas.leader(shardId);
        if (!replicas.leadershipReady(shardId, leader.epoch())) {
            throw new ShardUnavailableException("o primary eleito ainda não sincronizou o backup do shard " + shardId);
        }
        PrimaryLocation location = replicas.location(shardId, leader.replicaId());
        if (location == null) {
            throw new ShardUnavailableException("endereço do primary do shard " + shardId + " desconhecido");
        }
        return new PrimaryLocation(location.shardId(), location.replicaId(), location.httpUrl(), leader.epoch());
    }

    /**
     * Confirma, antes e depois de cada escrita, que esta réplica é o primary da época atual, que a
     * época está pronta, que esta réplica está registada como viva e que há um backup vivo (I11,
     * I13, I14). Senão lança ShardUnavailableException.
     */
    @Override
    public void assertLocalLeadership() {
        LeadershipRecord leader = replicas.leader(localReplica.shardId());
        if (leader.replicaId() != localReplica.replicaId()) {
            throw new ShardUnavailableException("esta réplica já não é primary na época " + leader.epoch());
        }
        if (!replicas.leadershipReady(localReplica.shardId(), leader.epoch())) {
            throw new ShardUnavailableException("o primary eleito ainda não sincronizou o backup");
        }
        // Lança 503 se esta réplica não está registada como viva (sessão expirada ou a reintegrar).
        replicas.location(localReplica.shardId(), localReplica.replicaId());
        if (!replicas.hasSynchronizedWriteQuorum(localReplica.shardId())) {
            throw new ShardUnavailableException(
                    "não há confirmação de duas réplicas sincronizadas para o shard " + localReplica.shardId());
        }
    }
}
