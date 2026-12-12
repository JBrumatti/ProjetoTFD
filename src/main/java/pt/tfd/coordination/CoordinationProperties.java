package pt.tfd.coordination;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "tfd.coordination")
/** Opções de ligação e sessão usadas pelo módulo de coordenação ZooKeeper. */
public record CoordinationProperties(
        /** Liga ou desliga a integração com o ZooKeeper. */
        boolean enabled,
        /** Tempo sem contacto após o qual o ZooKeeper considera a sessão expirada. */
        @NotNull Duration sessionTimeout,
        /** Tempo máximo que o arranque espera pela primeira ligação. */
        @NotNull Duration connectionTimeout) {
}
