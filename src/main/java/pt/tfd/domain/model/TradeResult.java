package pt.tfd.domain.model;

import java.math.BigDecimal;

// Resultado de uma operação executada, e o que fica guardado por requestId: uma repetição do mesmo
// pedido devolve este mesmo objeto (I6).
//
// Tem tudo o que é preciso para aplicar a operação ao estado da conta (Ledger.commit), sem voltar a
// consultar o catálogo. O tradeId é <userId>-<n>, com n a ordem da operação na conta. O total é
// price * quantity e o balance é o saldo depois da operação.
public record TradeResult(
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
     * Diz se o pedido tem os mesmos parâmetros que a operação que gerou este resultado (I7).
     *
     * @param command pedido repetido
     */
    public boolean sameParametersAs(TradeCommand command) {
        return userId == command.userId()
                && side == command.side()
                && symbol.equals(command.symbol())
                && quantity == command.quantity();
    }
}
