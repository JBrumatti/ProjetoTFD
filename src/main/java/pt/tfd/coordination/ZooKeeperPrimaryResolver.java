package pt.tfd.coordination;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.routing.PrimaryLocation;
import pt.tfd.routing.PrimaryResolver;

/** Resolve a liderança atual e o endereço efémero da réplica através do ZooKeeper. */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public final class ZooKeeperPrimaryResolver implements PrimaryResolver {

    private final ReplicaDirectory replicas;
    private final ReplicaProperties localReplica;

    public ZooKeeperPrimaryResolver(ReplicaDirectory replicas, ReplicaProperties localReplica) {
        this.replicas = replicas;
        this.localReplica = localReplica;
    }

    @Override
    public PrimaryLocation primaryOf(int shardId) {
        // Só encaminha para um líder publicado cuja época já esteja pronta para servir.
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

    @Override
    public void assertLocalLeadership() {
        // Antes de escrever, confirma liderança, sincronização e quórum de persistência.
        LeadershipRecord leader = replicas.leader(localReplica.shardId());
        if (leader.replicaId() != localReplica.replicaId()) {
            throw new ShardUnavailableException("esta réplica já não é primary na época " + leader.epoch());
        }
        if (!replicas.leadershipReady(localReplica.shardId(), leader.epoch())) {
            throw new ShardUnavailableException("o primary eleito ainda não sincronizou o backup");
        }
        replicas.location(localReplica.shardId(), localReplica.replicaId());
        if (!replicas.hasSynchronizedWriteQuorum(localReplica.shardId())) {
            throw new ShardUnavailableException(
                    "não há confirmação de duas réplicas sincronizadas para o shard " + localReplica.shardId());
        }
    }
}
