package pt.tfd.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

// Dados fixos do sistema, lidos de application.yml (tfd.data): contas pré-carregadas com dinheiro
// fictício e catálogo de ações com preços fixos. A lista de contas tem as de todos os shards; cada
// réplica carrega só as do seu.
@Validated
@ConfigurationProperties(prefix = "tfd.data")
public record TradingDataProperties(
        @NotNull @Valid List<AccountSeed> accounts,
        @NotEmpty Map<String, @NotNull @Positive BigDecimal> catalog) {

    // Conta pré-carregada com o seu saldo inicial.
    public record AccountSeed(@PositiveOrZero long id, @NotNull @PositiveOrZero BigDecimal balance) {
    }
}
