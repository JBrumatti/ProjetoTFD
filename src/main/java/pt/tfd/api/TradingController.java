package pt.tfd.api;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.TradingService;

/**
 * API REST de compra e venda. Os erros são traduzidos em {@link ApiExceptionHandler}.
 * Uma repetição com o mesmo {@code requestId} devolve a mesma resposta que a original.
 */
@RestController
@RequestMapping("/users/{id}")
public class TradingController {

    private final TradingService trading;

    public TradingController(TradingService trading) {
        this.trading = trading;
    }

    @PostMapping("/buy")
    public TradeResponse buy(@PathVariable long id, @Valid @RequestBody TradeRequest request) {
        return trade(id, Side.BUY, request);
    }

    @PostMapping("/sell")
    public TradeResponse sell(@PathVariable long id, @Valid @RequestBody TradeRequest request) {
        return trade(id, Side.SELL, request);
    }

    @GetMapping("/portfolio")
    public PortfolioResponse portfolio(@PathVariable long id) {
        return PortfolioResponse.from(trading.portfolio(id));
    }

    @GetMapping("/trades")
    public List<TradeResponse> trades(@PathVariable long id) {
        return trading.trades(id).stream().map(TradeResponse::from).toList();
    }

    private TradeResponse trade(long id, Side side, TradeRequest request) {
        var command = new TradeCommand(id, side, request.symbol(), request.quantity(), request.requestId());
        return TradeResponse.from(trading.execute(command));
    }
}
