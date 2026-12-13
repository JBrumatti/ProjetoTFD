package pt.tfd.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

// Corpo de POST /users/{id}/buy e POST /users/{id}/sell.
// O símbolo é passado a maiúsculas em TradeCommand. O requestId é único por conta: uma repetição
// com o mesmo valor devolve a resposta da original (I6).
public record TradeRequest(
        @NotBlank @Size(max = 16) String symbol,
        @NotNull @Positive Long quantity,
        @NotBlank @Size(max = 64) String requestId) {
}
