package pt.tfd.routing;

import pt.tfd.domain.exception.ShardUnavailableException;

/**
 * Descobre o primary de um shard.
 *
 * <p>O modo de desenvolvimento usa {@link StaticPrimaryResolver}. Com coordenação ativa, o
 * resolvedor lê a liderança e o endereço efémero publicados no ZooKeeper.
 *
 * <p>A resposta é só uma indicação para encaminhar, e pode estar desatualizada. Uma réplica que
 * se veja a si própria como primary <b>não</b> fica com isso autorizada a confirmar escritas: a
 * verificação da I11 (sessão ativa, época e liderança confirmadas no ZooKeeper) e das I13/I14
 * tem de estar no caminho de escrita do primary, e não aqui.
 */
public interface PrimaryResolver {

    /**
     * @throws ShardUnavailableException se não se conhece o primary do shard
     */
    PrimaryLocation primaryOf(int shardId);

    /** Valida, no próprio processo, que continua autorizado a aplicar e confirmar escritas. */
    default void assertLocalLeadership() {
        throw new ShardUnavailableException("o resolvedor não consegue validar a liderança local");
    }
}
