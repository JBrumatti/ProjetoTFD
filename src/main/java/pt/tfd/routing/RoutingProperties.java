package pt.tfd.routing;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

// Configuração do encaminhamento (tfd.routing em application.yml).
//
// - primaries: primary inicial de cada shard, no formato shard=réplica@url
//   (ex.: 0=1@http://shard0-r1:8080). Ver StaticPrimaryResolver.
// - connectTimeout: tempo máximo para abrir a ligação ao primary.
// - readTimeout: tempo máximo à espera da resposta do primary.
// - maxInFlightPerShard: reencaminhamentos em curso, no máximo, por shard de destino
//   (ver RequestForwarder, I15).
@Validated
@ConfigurationProperties(prefix = "tfd.routing")
public record RoutingProperties(
        @NotNull List<String> primaries,
        @DefaultValue("1s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue("32") @Min(1) int maxInFlightPerShard) {
}
