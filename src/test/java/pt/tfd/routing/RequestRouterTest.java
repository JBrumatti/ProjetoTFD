package pt.tfd.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.exception.ShardUnavailableException;

class RequestRouterTest {

    private final PrimaryResolver resolver = new StaticPrimaryResolver(
            List.of("0=1@http://shard0-r1:8080", "1=2@http://shard1-r2:8080"));

    @Test
    void primaryServesItsOwnShardLocally() {
        var router = new RequestRouter(0, 1, resolver);
        assertThat(router.route(42, false)).isInstanceOf(Route.Local.class);
        // Um pedido que já vem reencaminhado também é atendido: esta réplica é o primary.
        assertThat(router.route(42, true)).isInstanceOf(Route.Local.class);
    }

    @Test
    void accountOfOtherShardIsForwardedToItsPrimary() {
        var router = new RequestRouter(0, 1, resolver);
        assertThat(router.route(43, false))
                .isEqualTo(new Route.Forward(resolver.primaryOf(1)));
    }

    @Test
    void backupForwardsItsOwnShardToThePrimary() {
        // Os backups não atendem, nem leituras: podem estar atrasados em relação ao primary.
        var router = new RequestRouter(0, 2, resolver);
        assertThat(router.route(42, false))
                .isEqualTo(new Route.Forward(resolver.primaryOf(0)));
    }

    @Test
    void sameReplicaIdInAnotherShardIsNotThePrimary() {
        // A réplica 2 do shard 0 não é a réplica 2 do shard 1.
        var router = new RequestRouter(0, 2, resolver);
        assertThat(router.route(43, false)).isInstanceOf(Route.Forward.class);
    }

    @Test
    void forwardedRequestIsNeverForwardedAgain() { // I21: no máximo um salto, sem ciclos
        // Visões diferentes da liderança: quem reencaminhou julga que esta réplica é o primary,
        // mas esta não concorda. Recusa com 503 e o cliente repete com o mesmo requestId.
        var router = new RequestRouter(0, 2, resolver);
        assertThatThrownBy(() -> router.route(42, true))
                .isInstanceOf(ShardUnavailableException.class);
        assertThatThrownBy(() -> router.route(43, true))
                .isInstanceOf(ShardUnavailableException.class);
    }
}
