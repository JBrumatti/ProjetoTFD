package pt.tfd.domain.model;

import java.util.Locale;
import java.util.Objects;

/**
 * Pedido de compra ou venda recebido do cliente, ainda por validar.
 *
 * @param userId    conta afetada (cada operação afeta uma única conta)
 * @param side      compra ou venda
 * @param symbol    símbolo da ação, normalizado para maiúsculas
 * @param quantity  número de ações
 * @param requestId identificador do pedido, único por conta (ver I6 e I7)
 */
public record TradeCommand(long userId, Side side, String symbol, long quantity, String requestId) {

    public TradeCommand {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(requestId, "requestId");
        symbol = symbol.trim().toUpperCase(Locale.ROOT);
    }
}
