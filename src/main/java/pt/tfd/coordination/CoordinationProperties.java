package pt.tfd.coordination;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "tfd.coordination")
// Opções da coordenação ZooKeeper (tfd.coordination em application.yml).
//
// - enabled: liga ou desliga o ZooKeeper (ZOOKEEPER_ENABLED).
// - sessionTimeout: tempo sem contacto ao fim do qual o ZooKeeper dá a sessão como expirada.
// - connectionTimeout: tempo máximo que o arranque espera pela primeira ligação.
public record CoordinationProperties(
        boolean enabled,
        @NotNull Duration sessionTimeout,
        @NotNull Duration connectionTimeout) {
}
