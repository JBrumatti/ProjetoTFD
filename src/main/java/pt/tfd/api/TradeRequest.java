package pt.tfd.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Corpo de {@code POST /users/{id}/buy} e {@code POST /users/{id}/sell}.
 *
 * @param symbol    símbolo da ação (maiúsculas ou minúsculas)
 * @param quantity  número de ações, positivo
 * @param requestId identificador único por conta; repete-se ao repetir o pedido
 */
public record TradeRequest(
        @NotBlank @Size(max = 16) String symbol,
        @NotNull @Positive Long quantity,
        @NotBlank @Size(max = 64) String requestId) {
}
