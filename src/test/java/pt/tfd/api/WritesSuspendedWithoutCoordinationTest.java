package pt.tfd.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A réplica 1 do shard 0 com a configuração de produção sem coordenação
 * ({@link pt.tfd.routing.StaticPrimaryResolver}), sem o resolvedor de teste que autoriza escritas.
 *
 * <p>Sem prova de duas réplicas sincronizadas, as escritas são recusadas com 503 e não alteram o
 * estado (I14). Uma conta inexistente continua a ser 404, porque as contas são fixas (I20).
 */
@SpringBootTest(properties = {
        "tfd.replica.shard-id=0",
        "tfd.replica.replica-id=1",
        "tfd.routing.primaries=0=1@http://127.0.0.1:1,1=1@http://127.0.0.1:1",
        "tfd.replica.data-dir=target/test-data/${random.uuid}"
})
@AutoConfigureMockMvc
class WritesSuspendedWithoutCoordinationTest {

    private static final String BUY = "{\"symbol\": \"ACME\", \"quantity\": 1, \"requestId\": \"r1\"}";

    @Autowired
    private MockMvc mvc;

    @Test
    void writeIsRefusedWith503AndLeavesStateUnchanged() throws Exception { // I14
        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON).content(BUY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("SHARD_UNAVAILABLE"));

        mvc.perform(get("/users/42/portfolio"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(1000.00));
        mvc.perform(get("/users/42/trades"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void unknownAccountIs404EvenWhenWritesAreSuspended() throws Exception { // I20
        mvc.perform(post("/users/4242/buy").contentType(MediaType.APPLICATION_JSON).content(BUY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }
}
