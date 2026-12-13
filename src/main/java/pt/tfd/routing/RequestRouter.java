package pt.tfd.routing;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.ShardMath;
import pt.tfd.domain.exception.ShardUnavailableException;

// Decide se um pedido é atendido nesta réplica ou reencaminhado ao primary do shard da conta.
//
// Todas as réplicas são pontos de entrada (Active-Active). Só o primary do shard da conta executa
// o pedido; as outras reencaminham-no. Isto vale também para as leituras, porque os backups podem
// estar atrasados.
//
// Um pedido é reencaminhado no máximo uma vez. Se chegar já reencaminhado a uma réplica que não se
// vê como primary, as duas discordam sobre a liderança (por exemplo, durante uma mudança de líder).
// Em vez de o reencaminhar outra vez, o que podia criar um ciclo, recusa-o com 503 e o cliente
// repete-o com o mesmo requestId (I6, I21).
//
// Route.Local quer dizer só "não reencaminhar". Não prova que esta réplica é o líder válido: essa
// verificação (I11, I13, I14) está no caminho de escrita do primary. O cabeçalho de reencaminhamento
// só pode forçar um 503, nunca faz uma réplica atender um pedido.
@Component
public class RequestRouter {

    private final int shardId;
    private final int replicaId;
    private final PrimaryResolver resolver;

    /**
     * Cria o router para esta réplica (usado pelo Spring).
     *
     * @param replica identificação desta réplica
     * @param resolver descobre o primary de cada shard
     */
    @Autowired
    public RequestRouter(ReplicaProperties replica, PrimaryResolver resolver) {
        this(replica.shardId(), replica.replicaId(), resolver);
    }

    /**
     * Cria o router (usado nos testes).
     *
     * @param shardId shard desta réplica
     * @param replicaId identificador desta réplica
     * @param resolver descobre o primary de cada shard
     */
    public RequestRouter(int shardId, int replicaId, PrimaryResolver resolver) {
        this.shardId = shardId;
        this.replicaId = replicaId;
        this.resolver = resolver;
    }

    /**
     * Decide se o pedido é atendido aqui ou reencaminhado. Lança ShardUnavailableException se o
     * primary não é conhecido, ou se o pedido já foi reencaminhado e esta réplica não é o primary.
     *
     * @param userId conta do pedido
     * @param alreadyForwarded o pedido veio de outra réplica
     */
    public Route route(long userId, boolean alreadyForwarded) {
        int targetShard = ShardMath.shardOf(userId);
        PrimaryLocation primary = resolver.primaryOf(targetShard);
        if (primary.shardId() == shardId && primary.replicaId() == replicaId) {
            return new Route.Local();
        }
        if (alreadyForwarded) {
            throw new ShardUnavailableException("o pedido foi reencaminhado para a réplica " + replicaId
                    + " do shard " + shardId + ", que não é o primary do shard " + targetShard);
        }
        return new Route.Forward(primary);
    }
}
