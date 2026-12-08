package pt.tfd.routing;

import pt.tfd.ReplicaLocation;
import pt.tfd.domain.exception.ShardUnavailableException;

/**
 * Descobre o primary de um shard.
 *
 * <p>Por agora a única implementação é {@link StaticPrimaryResolver}, com o primary fixo na
 * configuração. Quando existir o módulo de coordenação, a implementação passa a ler a liderança
 * publicada no ZooKeeper e a atualizar a rota depois de uma mudança de líder.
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
    ReplicaLocation primaryOf(int shardId);
}
