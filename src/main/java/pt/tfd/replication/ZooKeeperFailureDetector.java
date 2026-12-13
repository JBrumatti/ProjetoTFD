package pt.tfd.replication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

// Detetor de falhas sobre o ZooKeeper: é suspeita a réplica cujo nó efémero em
// /tfd/replicas/{shardId} desapareceu, ou seja, cuja sessão expirou.
//
// - O ciclo de coordenação do ZooKeeperReplicaDirectory chama update a cada 250 ms com as réplicas
//   vivas. Os suspeitos são os pares que não estão vivos.
// - Quando o conjunto muda, chama a ação de setOnChange, para o URB reavaliar as mensagens à espera.
// - Uma sessão pode expirar com a réplica viva, por isso uma réplica suspeita é tratada como
//   falhada (I22).
// - O conjunto é volatile e substituído por uma cópia imutável, nunca alterado. O URB lê-o noutra
//   thread e vê sempre um conjunto completo, sem lock.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public class ZooKeeperFailureDetector implements FailureDetector {

    private final Set<Integer> peersIds;
    private volatile Set<Integer> suspectedIds = Set.of();
    private Runnable onChange = () -> {};

    /**
     * Lê os identificadores dos pares a partir de PEERS.
     *
     * @param replicaProperties configuração desta réplica
     */
    public ZooKeeperFailureDetector(ReplicaProperties replicaProperties) {
        this.peersIds = replicaProperties.peers().stream()
                .map(p -> PeerAddress.parse(p).replicaId())
                .collect(Collectors.toSet());
    }

    /** Devolve o conjunto atual de suspeitos. */
    @Override
    public Set<Integer> suspected() {
        return this.suspectedIds;
    }

    /**
     * Recalcula os suspeitos e, se mudaram, avisa quem se registou em setOnChange.
     *
     * @param aliveIds réplicas com nó efémero no ZooKeeper
     */
    public void update(Set<Integer> aliveIds) {
        Set<Integer> newSuspectedIds = new HashSet<>(peersIds);
        newSuspectedIds.removeAll(aliveIds);

        if (!newSuspectedIds.equals(this.suspectedIds)) {
            this.suspectedIds = Set.copyOf(newSuspectedIds);
            this.onChange.run();
        }
    }

    /**
     * Regista a ação a correr quando o conjunto de suspeitos muda.
     *
     * @param action ação a correr
     */
    public void setOnChange(Runnable action) { onChange = action; }
}
