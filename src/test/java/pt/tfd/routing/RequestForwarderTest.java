package pt.tfd.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import pt.tfd.ReplicaLocation;
import pt.tfd.api.TradeRequest;
import pt.tfd.domain.exception.ShardUnavailableException;

/** Reencaminhamento sobre HTTP real, contra um primary falso e contra primaries que não respondem. */
class RequestForwarderTest {

    private FakePrimary primary;
    private final RequestForwarder forwarder = new RequestForwarder(RestClient.builder(),
            new RoutingProperties(List.of(), Duration.ofMillis(500), Duration.ofMillis(500), 32));

    @BeforeEach
    void start() throws Exception {
        primary = new FakePrimary();
    }

    @AfterEach
    void stop() {
        primary.close();
    }

    private ReplicaLocation at(URI url) {
        return new ReplicaLocation(0, 1, url);
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Test
    void forwardsSameBodyAndMarksTheRequest() { // I6: o requestId segue igual
        primary.respond(200, "application/json", "{\"tradeId\":\"42-1\"}", Map.of());

        var response = forwarder.forward(at(primary.url()), HttpMethod.POST, "/users/42/buy",
                new TradeRequest("ACME", 5L, "C42-001"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(text(response.getBody())).isEqualTo("{\"tradeId\":\"42-1\"}");
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        assertThat(primary.received).hasSize(1);
        var received = primary.received.get(0);
        assertThat(received.method()).isEqualTo("POST");
        assertThat(received.path()).isEqualTo("/users/42/buy");
        assertThat(received.forwardedHeader()).isEqualTo("true");
        assertThat(received.contentType()).startsWith("application/json");
        assertThat(received.body()).contains("\"requestId\":\"C42-001\"")
                .contains("\"symbol\":\"ACME\"").contains("\"quantity\":5");
    }

    @Test
    void readsAreForwardedWithoutBody() {
        primary.respond(200, "application/json", "{\"balance\":1000.00}", Map.of());

        var response = forwarder.forward(at(primary.url()), HttpMethod.GET, "/users/42/portfolio", null);

        assertThat(text(response.getBody())).isEqualTo("{\"balance\":1000.00}");
        assertThat(primary.received.get(0).method()).isEqualTo("GET");
        assertThat(primary.received.get(0).body()).isEmpty();
    }

    @Test
    void errorFromPrimaryPassesThroughUnchanged() { // I20
        String problem = "{\"status\":409,\"code\":\"REQUEST_ID_CONFLICT\"}";
        primary.respond(409, "application/problem+json", problem, Map.of());

        var response = forwarder.forward(at(primary.url()), HttpMethod.POST, "/users/42/sell",
                new TradeRequest("ACME", 5L, "C42-001"));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getHeaders().getContentType())
                .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(text(response.getBody())).isEqualTo(problem);
    }

    @Test
    void unavailableFromPrimaryKeepsRetryAfter() { // I14, I20
        primary.respond(503, "application/problem+json", "{\"code\":\"SHARD_UNAVAILABLE\"}",
                Map.of("Retry-After", "1"));

        var response = forwarder.forward(at(primary.url()), HttpMethod.POST, "/users/42/buy",
                new TradeRequest("ACME", 1L, "r"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    }

    @Test
    void primaryNotListeningIsShardUnavailable() throws Exception { // falha: processo parado
        int closedPort;
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> forwarder.forward(at(URI.create("http://127.0.0.1:" + closedPort)),
                HttpMethod.POST, "/users/42/buy", new TradeRequest("ACME", 1L, "r")))
                .isInstanceOf(ShardUnavailableException.class)
                .hasMessageContaining("mesmo requestId");
    }

    @Test
    void primaryThatNeverAnswersIsShardUnavailableAfterTimeout() throws Exception { // falha: atraso
        // Aceita a ligação mas nunca responde: pode ser só lento. O pedido recebe 503 e o cliente
        // repete-o; o encaminhamento não declara o primary como falhado.
        List<Socket> accepted = new CopyOnWriteArrayList<>();
        try (var silent = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        accepted.add(silent.accept());
                    }
                } catch (Exception closed) {
                    // o servidor foi fechado no fim do teste
                }
            });
            URI url = URI.create("http://127.0.0.1:" + silent.getLocalPort());

            long start = System.nanoTime();
            assertThatThrownBy(() -> forwarder.forward(at(url), HttpMethod.POST, "/users/42/buy",
                    new TradeRequest("ACME", 1L, "r")))
                    .isInstanceOf(ShardUnavailableException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));

            silent.close();
            acceptor.join(1000);
        } finally {
            for (Socket s : accepted) {
                s.close();
            }
        }
    }

    @Test
    void pausedPrimaryOfOneShardDoesNotBlockTheOther() throws Exception { // I15
        // Limite de 1 reencaminhamento em curso por shard. O primary do shard 0 está pausado:
        // aceita a ligação mas não responde, e prende o único lugar até ao timeout.
        var limited = new RequestForwarder(RestClient.builder(),
                new RoutingProperties(List.of(), Duration.ofMillis(500), Duration.ofSeconds(3), 1));
        primary.respond(200, "application/json", "{\"userId\":43}", Map.of());
        var shard1 = new ReplicaLocation(1, 1, primary.url());

        List<Socket> accepted = new CopyOnWriteArrayList<>();
        try (var paused = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        accepted.add(paused.accept());
                    }
                } catch (Exception closed) {
                    // o servidor foi fechado no fim do teste
                }
            });
            var shard0 = new ReplicaLocation(0, 1, URI.create("http://127.0.0.1:" + paused.getLocalPort()));
            Thread stuck = Thread.ofVirtual().start(() -> {
                try {
                    limited.forward(shard0, HttpMethod.GET, "/users/42/portfolio", null);
                } catch (ShardUnavailableException expected) {
                    // timeout no fim do teste
                }
            });
            while (accepted.isEmpty()) {
                Thread.sleep(10);
            }

            // Outro pedido ao shard 0: recusado logo, sem esperar pelo timeout.
            long start = System.nanoTime();
            assertThatThrownBy(() -> limited.forward(shard0, HttpMethod.GET, "/users/44/portfolio", null))
                    .isInstanceOf(ShardUnavailableException.class)
                    .hasMessageContaining("em curso");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));

            // O shard 1 continua a ser atendido pela mesma réplica.
            var response = limited.forward(shard1, HttpMethod.GET, "/users/43/portfolio", null);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

            stuck.join(5000);
            assertThat(stuck.isAlive()).isFalse();
        } finally {
            for (Socket s : accepted) {
                s.close();
            }
        }

        // Depois do timeout o lugar fica livre outra vez.
        assertThat(limited.forward(shard1, HttpMethod.GET, "/users/43/portfolio", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }
}
