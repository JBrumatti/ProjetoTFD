package pt.tfd.domain.model;

import java.math.BigDecimal;

/**
 * Resultado de uma operação executada. É também o que fica guardado por {@code requestId}:
 * uma repetição do mesmo pedido devolve exatamente este objeto (I6).
 *
 * <p>Contém tudo o que é preciso para aplicar a operação ao estado da conta
 * ({@link pt.tfd.storage.Ledger#commit(TradeResult)}), sem voltar a consultar o catálogo.
 *
 * @param tradeId   identificador da operação, {@code <userId>-<n>} (n-ésima operação da conta)
 * @param requestId identificador do pedido do cliente
 * @param userId    conta afetada
 * @param side      compra ou venda
 * @param symbol    símbolo da ação
 * @param quantity  número de ações
 * @param price     preço unitário aplicado
 * @param total     {@code price * quantity}
 * @param balance   saldo da conta depois da operação
 */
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

    /** Indica se o pedido tem os mesmos parâmetros que a operação que gerou este resultado (I7). */
    public boolean sameParametersAs(TradeCommand command) {
        return userId == command.userId()
                && side == command.side()
                && symbol.equals(command.symbol())
                && quantity == command.quantity();
    }
}
