package pt.tfd.replication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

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
