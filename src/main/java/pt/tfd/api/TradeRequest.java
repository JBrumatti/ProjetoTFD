package pt.tfd.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Corpo de {@code POST /users/{id}/buy} e {@code POST /users/{id}/sell}.
 *
 * @param symbol    símbolo da ação; normalizado para maiúsculas em {@code TradeCommand}
 * @param quantity  número de ações, positivo
 * @param requestId identificador único por conta. Uma repetição com o mesmo valor devolve a
 *                  resposta da original (I6)
 */
public record TradeRequest(
        @NotBlank @Size(max = 16) String symbol,
        @NotNull @Positive Long quantity,
        @NotBlank @Size(max = 64) String requestId) {
}
