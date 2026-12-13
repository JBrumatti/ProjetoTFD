package pt.tfd.domain.model;

import java.util.Locale;
import java.util.Objects;

// Pedido de compra ou venda recebido do cliente, ainda por validar. Cada operação afeta uma
// única conta. O símbolo é passado a maiúsculas. O requestId é único por conta (I6, I7).
public record TradeCommand(long userId, Side side, String symbol, long quantity, String requestId) {

    /**
     * Rejeita campos nulos e passa o símbolo a maiúsculas.
     *
     * @param userId conta
     * @param side compra ou venda
     * @param symbol símbolo da ação
     * @param quantity número de ações
     * @param requestId identificador do pedido
     */
    public TradeCommand {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(requestId, "requestId");
        symbol = symbol.trim().toUpperCase(Locale.ROOT);
    }
}
