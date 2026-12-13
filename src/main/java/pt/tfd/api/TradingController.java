package pt.tfd.api;

import jakarta.validation.Valid;
import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.tfd.domain.TradingService;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.routing.RequestForwarder;
import pt.tfd.routing.RequestRouter;
import pt.tfd.routing.Route;

/**
 * API REST de compra e venda. Os erros são traduzidos em {@link ApiExceptionHandler}.
 *
 * <p>Qualquer réplica aceita qualquer pedido. Se não for o primary do shard da conta, reencaminha-o
 * e devolve a resposta do primary tal como veio (ver {@link RequestRouter}). Por isso os métodos
 * devolvem {@code ResponseEntity<?>}.
 */
@RestController
@RequestMapping("/users/{id}")
public class TradingController {

    private final TradingService trading;
    private final RequestRouter router;
    private final RequestForwarder forwarder;

    public TradingController(TradingService trading, RequestRouter router, RequestForwarder forwarder) {
        this.trading = trading;
        this.router = router;
        this.forwarder = forwarder;
    }

    @PostMapping("/buy")
    public ResponseEntity<?> buy(@PathVariable long id, @Valid @RequestBody TradeRequest request,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return trade(id, Side.BUY, "buy", request, forwarded != null);
    }

    @PostMapping("/sell")
    public ResponseEntity<?> sell(@PathVariable long id, @Valid @RequestBody TradeRequest request,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return trade(id, Side.SELL, "sell", request, forwarded != null);
    }

    @GetMapping("/portfolio")
    public ResponseEntity<?> portfolio(@PathVariable long id,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return dispatch(id, "portfolio", HttpMethod.GET, null, forwarded != null,
                () -> PortfolioResponse.from(trading.portfolio(id)));
    }

    @GetMapping("/trades")
    public ResponseEntity<?> trades(@PathVariable long id,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return dispatch(id, "trades", HttpMethod.GET, null, forwarded != null,
                () -> trading.trades(id).stream().map(TradeResponse::from).toList());
    }

    private ResponseEntity<?> trade(long id, Side side, String op, TradeRequest request, boolean forwarded) {
        return dispatch(id, op, HttpMethod.POST, request, forwarded, () -> {
            var command = new TradeCommand(id, side, request.symbol(), request.quantity(), request.requestId());
            return TradeResponse.from(trading.execute(command));
        });
    }

    /**
     * Atende o pedido aqui ou reencaminha-o. {@code local} só corre quando a rota é local, para
     * que uma réplica que não é o primary nunca execute a operação.
     *
     * @param op        último segmento do caminho ({@code buy}, {@code portfolio}...), usado para
     *                  reconstruir o URL no primary
     * @param forwarded o pedido trazia o cabeçalho {@link RequestForwarder#FORWARDED_HEADER}
     */
    private ResponseEntity<?> dispatch(long id, String op, HttpMethod method, Object body, boolean forwarded,
            Supplier<?> local) {
        return switch (router.route(id, forwarded)) {
            case Route.Local ignored -> ResponseEntity.ok(local.get());
            case Route.Forward f -> forwarder.forward(f.primary(), method, "/users/" + id + "/" + op, body);
        };
    }
}
