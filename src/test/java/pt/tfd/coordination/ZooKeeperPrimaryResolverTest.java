package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.routing.PrimaryLocation;

class ZooKeeperPrimaryResolverTest {

    @Test
    void resolvesPublishedLeaderAndItsEphemeralAddress() {
        ReplicaDirectory directory = mock(ReplicaDirectory.class);
        when(directory.leader(0)).thenReturn(new LeadershipRecord(2, 8));
        when(directory.leadershipReady(0, 8)).thenReturn(true);
        when(directory.location(0, 2))
                .thenReturn(new PrimaryLocation(0, 2, URI.create("http://shard0-r2:8080")));

        ReplicaProperties local = new ReplicaProperties(1, 0, 9000, "target/test-data", List.of(),
                "http://shard0-r1:8080", "localhost:2181");
        PrimaryLocation location = new ZooKeeperPrimaryResolver(directory, local).primaryOf(0);

        assertThat(location.replicaId()).isEqualTo(2);
        assertThat(location.httpUrl()).isEqualTo(URI.create("http://shard0-r2:8080"));
        assertThat(location.epoch()).isEqualTo(8);
    }

    @Test
    void suspendsWritesWhenReplicationCannotProveTwoSynchronizedReplicas() {
        ReplicaDirectory directory = mock(ReplicaDirectory.class);
        when(directory.leader(0)).thenReturn(new LeadershipRecord(1, 1));
        when(directory.leadershipReady(0, 1)).thenReturn(true);
        when(directory.location(0, 1))
                .thenReturn(new PrimaryLocation(0, 1, URI.create("http://shard0-r1:8080")));
        var local = new ReplicaProperties(1, 0, 9000, "target/test-data", List.of(),
                "http://shard0-r1:8080", "localhost:2181");

        assertThatThrownBy(() -> new ZooKeeperPrimaryResolver(directory, local).assertLocalLeadership())
                .isInstanceOf(ShardUnavailableException.class)
                .hasMessageContaining("duas réplicas sincronizadas");
    }

    @Test
    void aceitaEscritasQuandoHaPeloMenosUmBackupVivoEmDia() {
        ReplicaDirectory directory = mock(ReplicaDirectory.class);
        when(directory.leader(0)).thenReturn(new LeadershipRecord(1, 1));
        when(directory.leadershipReady(0, 1)).thenReturn(true);
        when(directory.location(0, 1))
                .thenReturn(new PrimaryLocation(0, 1, URI.create("http://shard0-r1:8080")));
        when(directory.hasSynchronizedWriteQuorum(0)).thenReturn(true);
        var local = new ReplicaProperties(1, 0, 9000, "target/test-data", List.of(),
                "http://shard0-r1:8080", "localhost:2181");

        new ZooKeeperPrimaryResolver(directory, local).assertLocalLeadership();   // não lança exceção
    }

    @Test
    void doesNotRouteTrafficToLeaderBeforeBackupSynchronization() {
        ReplicaDirectory directory = mock(ReplicaDirectory.class);
        when(directory.leader(0)).thenReturn(new LeadershipRecord(2, 8));
        when(directory.leadershipReady(0, 8)).thenReturn(false);
        var local = new ReplicaProperties(1, 0, 9000, "target/test-data", List.of(),
                "http://shard0-r1:8080", "localhost:2181");

        assertThatThrownBy(() -> new ZooKeeperPrimaryResolver(directory, local).primaryOf(0))
                .isInstanceOf(ShardUnavailableException.class)
                .hasMessageContaining("ainda não sincronizou");
    }
}
