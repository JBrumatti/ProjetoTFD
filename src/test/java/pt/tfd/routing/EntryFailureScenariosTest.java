package pt.tfd.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;
import pt.tfd.api.TradeRequest;
import pt.tfd.testsupport.WritesAllowedConfig;

/**
 * Cenários de falha do ponto de entrada, contra um primary real (a réplica 1 do shard 0, num
 * servidor HTTP verdadeiro). As réplicas de entrada A e B são simuladas por dois
 * {@link RequestForwarder}, como fariam duas réplicas diferentes.
 *
 * <p>Demonstra que a correção não depende de qual réplica recebe o pedido (I21): a mesma
 * operação, repetida por outra entrada com o mesmo {@code requestId}, tem no máximo um efeito (I6).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "tfd.replica.shard-id=0",
        "tfd.replica.replica-id=1",
        "tfd.routing.primaries=0=1@http://127.0.0.1:1,1=1@http://127.0.0.1:1",
        "tfd.replica.data-dir=target/test-data/${random.uuid}"
})
@Import(WritesAllowedConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EntryFailureScenariosTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper json;

    private PrimaryLocation primary;
    private RequestForwarder entryA;
    private RequestForwarder entryB;

    @BeforeEach
    void entries() {
        primary = new PrimaryLocation(0, 1, URI.create("http://127.0.0.1:" + port));
        var routing = new RoutingProperties(List.of(), Duration.ofSeconds(1), Duration.ofSeconds(5), 32);
        entryA = new RequestForwarder(RestClient.builder(), routing);
        entryB = new RequestForwarder(RestClient.builder(), routing);
    }

    private ResponseEntity<byte[]> buy(RequestForwarder entry, long qty, String requestId) {
        return entry.forward(primary, HttpMethod.POST, "/users/42/buy", new TradeRequest("ACME", qty, requestId));
    }

    private JsonNode body(ResponseEntity<byte[]> response) throws Exception {
        return json.readTree(response.getBody());
    }

    @Test
    void entryFailsBeforeAnsweringClientRepeatsThroughAnotherEntry() throws Exception { // I6, I21
        // A entrada A reencaminha a compra; o primary executa-a, mas A falha antes de responder
        // ao cliente (a resposta perde-se).
        ResponseEntity<byte[]> lost = buy(entryA, 5, "C42-001");
        assertThat(lost.getStatusCode().value()).isEqualTo(200);

        // O cliente não sabe se a compra foi feita e repete-a pela entrada B, com o mesmo requestId.
        ResponseEntity<byte[]> retry = buy(entryB, 5, "C42-001");
        assertThat(retry.getStatusCode().value()).isEqualTo(200);
        assertThat(body(retry)).isEqualTo(body(lost));

        // Um único efeito: 1000 - 5 x 100 = 500, uma só operação no histórico.
        JsonNode portfolio = body(entryB.forward(primary, HttpMethod.GET, "/users/42/portfolio", null));
        assertThat(portfolio.get("balance").decimalValue()).isEqualByComparingTo("500.00");
        assertThat(portfolio.get("positions").get("ACME").asLong()).isEqualTo(5);
        JsonNode trades = body(entryA.forward(primary, HttpMethod.GET, "/users/42/trades", null));
        assertThat(trades).hasSize(1);
    }

    @Test
    void sameRequestThroughTwoEntriesAtOnceHasOneEffect() throws Exception { // I6, I21
        var both = race(() -> buy(entryA, 5, "C42-001"), () -> buy(entryB, 5, "C42-001"));

        assertThat(both.get(0).getStatusCode().value()).isEqualTo(200);
        assertThat(both.get(1).getStatusCode().value()).isEqualTo(200);
        assertThat(body(both.get(0)).get("tradeId")).isEqualTo(body(both.get(1)).get("tradeId"));
        JsonNode trades = body(entryA.forward(primary, HttpMethod.GET, "/users/42/trades", null));
        assertThat(trades).hasSize(1);
    }

    @Test
    void concurrentBuysThroughDifferentEntriesCannotOverdraw() throws Exception { // I5, I8
        // Duas compras de 800 com saldo de 1000, cada uma por uma entrada diferente: só uma passa,
        // porque as duas acabam no mesmo primary, que executa as escritas em série.
        var both = race(() -> buy(entryA, 8, "A"), () -> buy(entryB, 8, "B"));

        var statuses = both.stream().map(r -> r.getStatusCode().value()).sorted().toList();
        assertThat(statuses).containsExactly(200, 422);
        JsonNode portfolio = body(entryA.forward(primary, HttpMethod.GET, "/users/42/portfolio", null));
        assertThat(portfolio.get("balance").decimalValue()).isEqualByComparingTo("200.00");
    }

    @Test
    void reusedRequestIdThroughAnotherEntryIsAConflict() throws Exception { // I7, I20
        assertThat(buy(entryA, 5, "C42-001").getStatusCode().value()).isEqualTo(200);

        ResponseEntity<byte[]> conflict = entryB.forward(primary, HttpMethod.POST, "/users/42/sell",
                new TradeRequest("ACME", 5L, "C42-001"));

        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(body(conflict).get("code").asText()).isEqualTo("REQUEST_ID_CONFLICT");
    }

    private static List<ResponseEntity<byte[]>> race(
            Callable<ResponseEntity<byte[]>> first, Callable<ResponseEntity<byte[]>> second) throws Exception {
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                go.await();
                return first.call();
            });
            var b = pool.submit(() -> {
                go.await();
                return second.call();
            });
            go.countDown();
            return List.of(a.get(), b.get());
        }
    }
}
