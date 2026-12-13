package pt.tfd.coordination;

// Caminhos dos nós no ZooKeeper. Os nós efémeros desaparecem quando a sessão da réplica expira.
final class ZooKeeperPaths {

    private ZooKeeperPaths() {
    }

    /**
     * Nó efémero com o endereço HTTP de uma réplica viva.
     *
     * @param shardId shard
     * @param replicaId réplica
     */
    static String replica(int shardId, int replicaId) {
        return "/tfd/replicas/" + shardId + "/" + replicaId;
    }

    /**
     * Pasta das réplicas vivas do shard.
     *
     * @param shardId shard
     */
    static String shardChildren(int shardId) {
        return "/tfd/replicas/" + shardId;
    }

    /**
     * Nó efémero com o primary atual e a época.
     *
     * @param shardId shard
     */
    static String leader(int shardId) {
        return "/tfd/shards/" + shardId + "/leader";
    }

    /**
     * Nó que diz se o primary da época já tem os backups em dia.
     *
     * @param shardId shard
     */
    static String readiness(int shardId) {
        return "/tfd/shards/" + shardId + "/leader-ready";
    }

    /**
     * Contador persistente da época, aumenta em cada eleição.
     *
     * @param shardId shard
     */
    static String epoch(int shardId) {
        return "/tfd/shards/" + shardId + "/epoch";
    }

    /**
     * Primary anterior, que não entra na eleição seguinte.
     *
     * @param shardId shard
     */
    static String lastLeader(int shardId) {
        return "/tfd/shards/" + shardId + "/last-leader";
    }

    /**
     * Pasta dos resumos de log das réplicas.
     *
     * @param shardId shard
     */
    static String candidates(int shardId) {
        return "/tfd/shards/" + shardId + "/candidates";
    }

    /**
     * Resumo do log de uma réplica.
     *
     * @param shardId shard
     * @param replicaId réplica
     */
    static String candidate(int shardId, int replicaId) {
        return candidates(shardId) + "/" + replicaId;
    }

    /**
     * Marca que o primary inicial do shard já foi publicado.
     *
     * @param shardId shard
     */
    static String initialized(int shardId) {
        return "/tfd/shards/" + shardId + "/initialized";
    }
}
