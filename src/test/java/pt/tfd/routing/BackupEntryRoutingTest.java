package pt.tfd.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A réplica 2 do shard 0 (um backup) como ponto de entrada: reencaminha tudo ao primary do shard
 * da conta, incluindo as contas do seu próprio shard, e devolve a resposta dele sem alterações.
 */
@SpringBootTest(properties = {
        "tfd.replica.shard-id=0",
        "tfd.replica.replica-id=2",
        "tfd.replica.data-dir=target/test-data/${random.uuid}"
})
@AutoConfigureMockMvc
class BackupEntryRoutingTest {

    private static final FakePrimary SHARD0 = start();
    private static final FakePrimary SHARD1 = start();

    @DynamicPropertySource
    static void primaries(DynamicPropertyRegistry registry) {
        registry.add("tfd.routing.primaries", () -> "0=1@" + SHARD0.url() + ",1=1@" + SHARD1.url());
    }

    @Autowired
    private MockMvc mvc;

    private static FakePrimary start() {
        try {
            return new FakePrimary();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stop() {
        SHARD0.close();
        SHARD1.close();
    }

    @BeforeEach
    void reset() {
        SHARD0.received.clear();
        SHARD1.received.clear();
        SHARD0.respond(200, "application/json", "{}", Map.of());
        SHARD1.respond(200, "application/json", "{}", Map.of());
    }

    private static final String BUY = "{\"symbol\": \"ACME\", \"quantity\": 5, \"requestId\": \"C42-001\"}";

    @Test
    void backupForwardsWriteOfItsOwnShardToThePrimary() throws Exception {
        SHARD0.respond(200, "application/json", "{\"tradeId\":\"42-1\",\"balance\":500.00}", Map.of());

        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON).content(BUY))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"tradeId\":\"42-1\",\"balance\":500.00}", true));

        assertThat(SHARD0.received).hasSize(1);
        assertThat(SHARD0.received.get(0).path()).isEqualTo("/users/42/buy");
        assertThat(SHARD0.received.get(0).body()).contains("\"requestId\":\"C42-001\"");
        assertThat(SHARD1.received).isEmpty();
    }

    @Test
    void readOfOtherShardGoesToThatShardsPrimary() throws Exception {
        SHARD1.respond(200, "application/json", "{\"userId\":43,\"balance\":1000.00}", Map.of());

        mvc.perform(get("/users/43/portfolio"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(43));

        assertThat(SHARD1.received).hasSize(1);
        assertThat(SHARD1.received.get(0).method()).isEqualTo("GET");
        assertThat(SHARD1.received.get(0).path()).isEqualTo("/users/43/portfolio");
        assertThat(SHARD0.received).isEmpty();
    }

    @Test
    void primaryErrorReachesTheClientUnchanged() throws Exception { // I20
        SHARD0.respond(422, "application/problem+json",
                "{\"status\":422,\"code\":\"INSUFFICIENT_FUNDS\"}", Map.of());

        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON).content(BUY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
    }

    @Test
    void invalidRequestIsRejectedBeforeForwarding() throws Exception {
        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\": \"ACME\", \"quantity\": 5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_ID"));

        assertThat(SHARD0.received).isEmpty();
    }

    @Test
    void forwardedRequestReachingABackupIsRefusedNotForwardedAgain() throws Exception { // I21
        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON).content(BUY)
                        .header(RequestForwarder.FORWARDED_HEADER, "true"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("SHARD_UNAVAILABLE"));

        assertThat(SHARD0.received).isEmpty();
        assertThat(SHARD1.received).isEmpty();
    }
}
