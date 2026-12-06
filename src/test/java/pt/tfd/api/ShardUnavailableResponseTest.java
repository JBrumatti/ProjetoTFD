package pt.tfd.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.TradingService;
import pt.tfd.routing.RequestForwarder;
import pt.tfd.routing.RequestRouter;
import pt.tfd.routing.Route;

/** O 503 (I14, I20) ainda não é produzido por nenhuma camada; verifica-se a tradução para HTTP. */
@WebMvcTest(TradingController.class)
class ShardUnavailableResponseTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private TradingService trading;

    @MockitoBean
    private RequestRouter router;

    @MockitoBean
    private RequestForwarder forwarder;

    @Test
    void shardUnavailableIs503WithRetryAfter() throws Exception {
        when(router.route(anyLong(), anyBoolean())).thenReturn(new Route.Local());
        when(trading.execute(any())).thenThrow(new ShardUnavailableException("sem primary"));

        mvc.perform(post("/users/42/buy").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\": \"ACME\", \"quantity\": 1, \"requestId\": \"r\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("SHARD_UNAVAILABLE"));
    }
}
