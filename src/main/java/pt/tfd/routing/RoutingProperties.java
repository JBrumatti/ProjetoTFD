package pt.tfd.routing;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Configuração do encaminhamento ({@code tfd.routing} em {@code application.yml}).
 *
 * @param primaries      primary de cada shard, no formato {@code shard=réplica@url}
 *                       (ex.: {@code 0=1@http://shard0-r1:8080}). Provisório, até a coordenação
 *                       publicar a liderança no ZooKeeper.
 * @param connectTimeout tempo máximo para abrir a ligação ao primary
 * @param readTimeout    tempo máximo à espera da resposta do primary
 * @param maxInFlightPerShard reencaminhamentos em curso, no máximo, para cada shard de destino.
 *                       Um primary pausado (aceita ligações mas não responde) prende uma thread
 *                       por pedido até ao timeout; o limite impede que isso esgote as threads
 *                       desta réplica e afete o outro shard (I15).
 */
@Validated
@ConfigurationProperties(prefix = "tfd.routing")
public record RoutingProperties(
        @NotNull List<String> primaries,
        @DefaultValue("1s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue("32") @Min(1) int maxInFlightPerShard) {
}
