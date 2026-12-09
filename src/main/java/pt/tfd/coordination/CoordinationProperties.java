package pt.tfd.coordination;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "tfd.coordination")
public record CoordinationProperties(
        boolean enabled,
        @NotNull Duration sessionTimeout,
        @NotNull Duration connectionTimeout) {
}
