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

// API REST de compra e venda. Os erros são traduzidos em ApiExceptionHandler.
//
// Qualquer réplica aceita qualquer pedido. Se não for o primary do shard da conta, reencaminha-o
// e devolve a resposta do primary tal como veio (ver RequestRouter). Por isso os métodos devolvem
// ResponseEntity<?>.
@RestController
@RequestMapping("/users/{id}")
public class TradingController {

    private final TradingService trading;
    private final RequestRouter router;
    private final RequestForwarder forwarder;

    /**
     * Cria o controller.
     *
     * @param trading serviço que executa as operações
     * @param router decide se o pedido é atendido aqui
     * @param forwarder reencaminha o pedido ao primary
     */
    public TradingController(TradingService trading, RequestRouter router, RequestForwarder forwarder) {
        this.trading = trading;
        this.router = router;
        this.forwarder = forwarder;
    }

    /**
     * Compra ações para a conta.
     *
     * @param id conta
     * @param request símbolo, quantidade e requestId
     * @param forwarded cabeçalho de reencaminhamento, se o pedido veio de outra réplica
     */
    @PostMapping("/buy")
    public ResponseEntity<?> buy(@PathVariable long id, @Valid @RequestBody TradeRequest request,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return trade(id, Side.BUY, "buy", request, forwarded != null);
    }

    /**
     * Vende ações da conta.
     *
     * @param id conta
     * @param request símbolo, quantidade e requestId
     * @param forwarded cabeçalho de reencaminhamento, se o pedido veio de outra réplica
     */
    @PostMapping("/sell")
    public ResponseEntity<?> sell(@PathVariable long id, @Valid @RequestBody TradeRequest request,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return trade(id, Side.SELL, "sell", request, forwarded != null);
    }

    /**
     * Devolve o saldo e as ações da conta.
     *
     * @param id conta
     * @param forwarded cabeçalho de reencaminhamento, se o pedido veio de outra réplica
     */
    @GetMapping("/portfolio")
    public ResponseEntity<?> portfolio(@PathVariable long id,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return dispatch(id, "portfolio", HttpMethod.GET, null, forwarded != null,
                () -> PortfolioResponse.from(trading.portfolio(id)));
    }

    /**
     * Devolve as compras e vendas confirmadas da conta.
     *
     * @param id conta
     * @param forwarded cabeçalho de reencaminhamento, se o pedido veio de outra réplica
     */
    @GetMapping("/trades")
    public ResponseEntity<?> trades(@PathVariable long id,
            @RequestHeader(name = RequestForwarder.FORWARDED_HEADER, required = false) String forwarded) {
        return dispatch(id, "trades", HttpMethod.GET, null, forwarded != null,
                () -> trading.trades(id).stream().map(TradeResponse::from).toList());
    }

    /**
     * Executa uma compra ou venda aqui, ou reencaminha-a ao primary.
     *
     * @param id conta
     * @param side compra ou venda
     * @param op fim do caminho: buy ou sell
     * @param request corpo do pedido
     * @param forwarded o pedido veio de outra réplica
     */
    private ResponseEntity<?> trade(long id, Side side, String op, TradeRequest request, boolean forwarded) {
        return dispatch(id, op, HttpMethod.POST, request, forwarded, () -> {
            var command = new TradeCommand(id, side, request.symbol(), request.quantity(), request.requestId());
            return TradeResponse.from(trading.execute(command));
        });
    }

    /**
     * Atende o pedido aqui ou reencaminha-o. O "local" só corre quando a rota é local, para que uma
     * réplica que não é o primary nunca execute a operação.
     *
     * @param id conta
     * @param op fim do caminho (buy, portfolio...), para reconstruir o URL no primary
     * @param method método HTTP
     * @param body corpo a reencaminhar, ou null nas leituras
     * @param forwarded o pedido veio de outra réplica
     * @param local operação a executar se a rota for local
     */
    private ResponseEntity<?> dispatch(long id, String op, HttpMethod method, Object body, boolean forwarded,
            Supplier<?> local) {
        return switch (router.route(id, forwarded)) {
            case Route.Local ignored -> ResponseEntity.ok(local.get());
            case Route.Forward f -> forwarder.forward(f.primary(), method, "/users/" + id + "/" + op, body);
        };
    }
}
