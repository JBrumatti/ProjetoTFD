package pt.tfd.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import pt.tfd.testsupport.WritesAllowedConfig;

/**
 * API completa sobre a réplica 1 do shard 0 (o primary), com os dados de {@code application.yml}.
 * O primary do shard 1 aponta para uma porta fechada: os pedidos de contas desse shard são
 * reencaminhados e recebem 503.
 */
@SpringBootTest(properties = {
        "tfd.replica.shard-id=0",
        "tfd.replica.replica-id=1",
        "tfd.routing.primaries=0=1@http://127.0.0.1:1,1=1@http://127.0.0.1:1",
        "tfd.replica.data-dir=target/test-data/${random.uuid}"
})
@Import(WritesAllowedConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TradingControllerTest {

    @Autowired
    private MockMvc mvc;

    private ResultActions write(String op, long user, String body) throws Exception {
        return mvc.perform(post("/users/{id}/" + op, user).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(String symbol, long qty, String requestId) {
        return """
                {"symbol": "%s", "quantity": %d, "requestId": "%s"}""".formatted(symbol, qty, requestId);
    }

    @Test
    void buyThenQueryPortfolioAndTrades() throws Exception {
        write("buy", 42, body("ACME", 5, "C42-001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tradeId").value("42-1"))
                .andExpect(jsonPath("$.side").value("BUY"))
                .andExpect(jsonPath("$.price").value(100.00))
                .andExpect(jsonPath("$.balance").value(500.00));

        mvc.perform(get("/users/42/portfolio"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(500.00))
                .andExpect(jsonPath("$.positions.ACME").value(5));

        mvc.perform(get("/users/42/trades"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].requestId").value("C42-001"));
    }

    @Test
    void sellCreditsBalance() throws Exception {
        write("buy", 42, body("ACME", 5, "r1")).andExpect(status().isOk());
        write("sell", 42, body("ACME", 2, "r2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.side").value("SELL"))
                .andExpect(jsonPath("$.balance").value(700.00));
    }

    @Test
    void repeatedRequestReturnsSameResponse() throws Exception { // I6
        String first = write("buy", 42, body("ACME", 5, "C42-001")).andReturn().getResponse().getContentAsString();
        write("buy", 42, body("ACME", 5, "C42-001"))
                .andExpect(status().isOk())
                .andExpect(content().json(first, true));
        mvc.perform(get("/users/42/portfolio")).andExpect(jsonPath("$.balance").value(500.00));
    }

    @Test
    void requestIdConflictIs409() throws Exception { // I7, I20
        write("buy", 42, body("ACME", 5, "C42-001")).andExpect(status().isOk());
        write("sell", 42, body("ACME", 5, "C42-001"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REQUEST_ID_CONFLICT"));
    }

    @Test
    void distinctErrors() throws Exception { // I20
        write("buy", 4242, body("ACME", 1, "r"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        mvc.perform(get("/users/4242/portfolio"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        write("buy", 42, body("NOPE", 1, "r"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SYMBOL"));
        write("buy", 42, body("ACME", 0, "r"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_QUANTITY"));
        write("buy", 42, body("ACME", 11, "r"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        write("sell", 42, body("ACME", 1, "r"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_SHARES"));
        // Conta do shard 1, cujo primary não responde: reencaminhado e recusado com 503 (I20, I21).
        write("buy", 43, body("ACME", 1, "r"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SHARD_UNAVAILABLE"));
    }

    @Test
    void malformedRequestsAre400() throws Exception {
        write("buy", 42, "{\"symbol\": \"ACME\", \"quantity\": 1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_ID"));
        write("buy", 42, "{\"symbol\": \"\", \"quantity\": 1, \"requestId\": \"r\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SYMBOL"));
        write("buy", 42, "{\"symbol\": \"ACME\", \"quantity\": \"x\", \"requestId\": \"r\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        write("buy", 42, "{\"symbol\": \"ACME\", \"quantity\": 1.9, \"requestId\": \"r\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        write("buy", 42, "{\"symbol\": \"ACME\", \"quantity\": \"5\", \"requestId\": \"r\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/users/42/portfolio")).andExpect(jsonPath("$.balance").value(1000.00));
        mvc.perform(get("/users/abc/portfolio"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
