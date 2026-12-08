package pt.tfd.routing;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaLocation;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.ShardMath;
import pt.tfd.domain.exception.ShardUnavailableException;

/**
 * Decide se um pedido é atendido nesta réplica ou reencaminhado ao primary do shard da conta.
 *
 * <p>Todas as réplicas são pontos de entrada (Active-Active): o cliente pode enviar qualquer
 * pedido a qualquer réplica. Só o primary do shard da conta o executa; as outras reencaminham-no.
 * Isto vale também para as leituras, porque os backups podem estar atrasados.
 *
 * <p>Um pedido é reencaminhado no máximo uma vez. Se chegar já reencaminhado a uma réplica que,
 * na sua visão, não é o primary, as duas réplicas discordam sobre a liderança (por exemplo,
 * durante uma mudança de líder). Em vez de o reencaminhar outra vez, o que podia criar um ciclo,
 * a réplica recusa-o com 503 e o cliente repete-o com o mesmo {@code requestId} (I6, I21).
 *
 * <p>{@link Route.Local} quer dizer só "não reencaminhar". Não prova que esta réplica é o líder
 * válido: essa verificação (I11, I13, I14) pertence ao caminho de escrita do primary. O
 * cabeçalho {@link RequestForwarder#FORWARDED_HEADER} só restringe (força um 503) e nunca faz
 * uma réplica atender um pedido.
 */
@Component
public class RequestRouter {

    private final int shardId;
    private final int replicaId;
    private final PrimaryResolver resolver;

    @Autowired
    public RequestRouter(ReplicaProperties replica, PrimaryResolver resolver) {
        this(replica.shardId(), replica.replicaId(), resolver);
    }

    public RequestRouter(int shardId, int replicaId, PrimaryResolver resolver) {
        this.shardId = shardId;
        this.replicaId = replicaId;
        this.resolver = resolver;
    }

    /**
     * @param userId           conta do pedido
     * @param alreadyForwarded o pedido veio de outra réplica
     * @throws ShardUnavailableException se o primary não é conhecido, ou se o pedido já foi
     *                                   reencaminhado e esta réplica não é o primary
     */
    public Route route(long userId, boolean alreadyForwarded) {
        int targetShard = ShardMath.shardOf(userId);
        ReplicaLocation primary = resolver.primaryOf(targetShard);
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
