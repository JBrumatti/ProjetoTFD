package pt.tfd.routing;

import pt.tfd.ReplicaLocation;

/** Decisão do encaminhamento para um pedido: atender aqui ou reencaminhar ao primary. */
public sealed interface Route {

    /** Esta réplica é o primary do shard da conta: atende o pedido localmente. */
    record Local() implements Route {
    }

    /** O pedido segue para o primary do shard da conta. */
    record Forward(ReplicaLocation primary) implements Route {
    }
}
