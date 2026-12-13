package pt.tfd.api;

import java.math.BigDecimal;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;

// Resposta a uma escrita confirmada e elemento do histórico.
public record TradeResponse(
        String tradeId,
        String requestId,
        long userId,
        Side side,
        String symbol,
        long quantity,
        BigDecimal price,
        BigDecimal total,
        BigDecimal balance) {

    /**
     * Converte o resultado de uma operação na resposta da API.
     *
     * @param r resultado da compra ou venda
     */
    static TradeResponse from(TradeResult r) {
        return new TradeResponse(r.tradeId(), r.requestId(), r.userId(), r.side(), r.symbol(),
                r.quantity(), r.price(), r.total(), r.balance());
    }
}
