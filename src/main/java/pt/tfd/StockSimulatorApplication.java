package pt.tfd;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Ponto de entrada de uma réplica. Cada réplica (3 por shard, 2 shards) é um processo
 * separado que corre esta aplicação com a sua própria configuração (ver {@link ReplicaProperties}).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class StockSimulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(StockSimulatorApplication.class, args);
    }
}
