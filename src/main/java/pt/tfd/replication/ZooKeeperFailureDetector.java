package pt.tfd.replication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Detetor de falhas sobre o ZooKeeper: é suspeita a réplica cujo nó efémero em
 * {@code /tfd/replicas/{shardId}} desapareceu, ou seja, cuja sessão expirou.
 *
 * <p>O ciclo de coordenação do {@code ZooKeeperReplicaDirectory} chama {@link #update} a cada
 * 250 ms com as réplicas vivas; os suspeitos são {@code pares − vivos}. Quando o conjunto muda,
 * avisa o URB ({@link #setOnChange}), que reavalia as mensagens à espera.
 *
 * <p>Uma sessão pode expirar com a réplica viva, por isso uma réplica suspeita é tratada como
 * falhada (I22). O conjunto é {@code volatile} e substituído por uma cópia imutável, nunca
 * alterado: o URB lê-o noutra thread e vê sempre um conjunto completo e atual, sem lock.
 */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public class ZooKeeperFailureDetector implements FailureDetector {

    private final Set<Integer> peersIds;
    private volatile Set<Integer> suspectedIds = Set.of();
    private Runnable onChange = () -> {};

    public ZooKeeperFailureDetector(ReplicaProperties replicaProperties) {
        this.peersIds = replicaProperties.peers().stream()
                .map(p -> PeerAddress.parse(p).replicaId())
                .collect(Collectors.toSet());
    }

    @Override
    public Set<Integer> suspected() {
        return this.suspectedIds;
    }

    public void update(Set<Integer> aliveIds) {
        Set<Integer> newSuspectedIds = new HashSet<>(peersIds);
        newSuspectedIds.removeAll(aliveIds);

        if (!newSuspectedIds.equals(this.suspectedIds)) {
            this.suspectedIds = Set.copyOf(newSuspectedIds);
            this.onChange.run();
        }
    }

    public void setOnChange(Runnable action) { onChange = action; }
}
