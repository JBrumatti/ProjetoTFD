package pt.tfd.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.exception.ShardUnavailableException;

class StaticPrimaryResolverTest {

    @Test
    void parsesOnePrimaryPerShard() {
        var resolver = new StaticPrimaryResolver(
                List.of("0=1@http://shard0-r1:8080", " 1=3@http://shard1-r3:8080 "));

        assertThat(resolver.primaryOf(0))
                .isEqualTo(new PrimaryLocation(0, 1, URI.create("http://shard0-r1:8080")));
        assertThat(resolver.primaryOf(1))
                .isEqualTo(new PrimaryLocation(1, 3, URI.create("http://shard1-r3:8080")));
    }

    @Test
    void rejectsMalformedEntryAtStartup() {
        assertThatThrownBy(() -> new StaticPrimaryResolver(List.of("0=shard0-r1:8080", "1=1@http://x:1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("formato");
    }

    @Test
    void rejectsMissingShardAtStartup() {
        assertThatThrownBy(() -> new StaticPrimaryResolver(List.of("0=1@http://shard0-r1:8080")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shard 1");
    }

    @Test
    void rejectsRepeatedShard() {
        assertThatThrownBy(() -> new StaticPrimaryResolver(
                List.of("0=1@http://a:1", "0=2@http://b:1", "1=1@http://c:1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repetido");
    }

    @Test
    void unknownShardIsUnavailable() {
        var resolver = new StaticPrimaryResolver(List.of("0=1@http://a:1", "1=1@http://b:1"));
        assertThatThrownBy(() -> resolver.primaryOf(7)).isInstanceOf(ShardUnavailableException.class);
    }

    @Test
    void staticRoutingCannotAuthorizeWritesWithoutReplicationReadiness() {
        var resolver = new StaticPrimaryResolver(List.of("0=1@http://a:1", "1=1@http://b:1"));

        assertThatThrownBy(resolver::assertLocalLeadership)
                .isInstanceOf(ShardUnavailableException.class)
                .hasMessageContaining("duas réplicas sincronizadas");
    }
}
