package pt.tfd.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import pt.tfd.routing.StaticPrimaryResolver;

/**
 * Para usar com {@code @Import} nos testes Spring que fazem escritas de ponta a ponta numa réplica
 * sem coordenação: mantém as rotas de {@code tfd.routing.primaries} e autoriza as escritas locais
 * (ver {@link WritesAllowedResolver}).
 */
@TestConfiguration
public class WritesAllowedConfig {

    @Bean
    @Primary
    WritesAllowedResolver writesAllowedResolver(StaticPrimaryResolver routing) {
        return new WritesAllowedResolver(routing);
    }
}
