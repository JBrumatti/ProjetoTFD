package pt.tfd.routing;

import pt.tfd.domain.exception.ShardUnavailableException;

// Descobre o primary de um shard: StaticPrimaryResolver sem coordenação, ZooKeeperPrimaryResolver
// com coordenação.
//
// A resposta de primaryOf é só uma indicação para encaminhar e pode estar desatualizada. Não
// autoriza escritas: para isso o caminho de escrita chama assertLocalLeadership (I11, I13, I14).
public interface PrimaryResolver {

    /**
     * Devolve o primary do shard. Lança ShardUnavailableException se não é conhecido.
     *
     * @param shardId shard
     */
    PrimaryLocation primaryOf(int shardId);

    /**
     * Confirma que esta réplica pode aplicar e confirmar escritas; senão lança
     * ShardUnavailableException. Por omissão recusa sempre.
     */
    default void assertLocalLeadership() {
        throw new ShardUnavailableException("o resolvedor não consegue validar a liderança local");
    }
}
