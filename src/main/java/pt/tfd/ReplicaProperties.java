package pt.tfd;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Identidade e configuração de uma réplica, lidas de {@code application.yml}
 * (que por sua vez lê variáveis de ambiente definidas no {@code docker-compose.yml}).
 *
 * @param replicaId       identificador da réplica dentro do shard (1, 2 ou 3)
 * @param shardId         shard a que a réplica pertence ({@code userId mod 2})
 * @param replicationPort porta TCP dos canais ponto a ponto entre réplicas
 * @param dataDir         diretório do armazenamento local (um volume por réplica)
 * @param peers           as outras réplicas do mesmo shard, no formato {@code id@host:porta}
 * @param httpUrl         endereço HTTP desta réplica, publicado no ZooKeeper
 * @param zookeeper       string de ligação ao ensemble ZooKeeper ({@code host:porta,...})
 */
@Validated
@ConfigurationProperties(prefix = "tfd.replica")
public record ReplicaProperties(
        @Min(1) int replicaId,
        @Min(0) int shardId,
        @Min(1) int replicationPort,
        @NotBlank String dataDir,
        @NotNull List<String> peers,
        @NotBlank String httpUrl,
        @NotBlank String zookeeper) {
}
