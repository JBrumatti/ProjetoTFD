package pt.tfd.coordination;

/** Constrói os caminhos usados para guardar coordenação e endereços no ZooKeeper. */
final class ZooKeeperPaths {

    private ZooKeeperPaths() {
    }

    static String replica(int shardId, int replicaId) {
        // Nó efémero com o endereço HTTP de uma réplica ativa.
        return "/tfd/replicas/" + shardId + "/" + replicaId;
    }

    static String shardChildren(int shardId) {
        return "/tfd/replicas/" + shardId;
    }

    static String leader(int shardId) {
        // Nó efémero com o identificador e a época do primary atual.
        return "/tfd/shards/" + shardId + "/leader";
    }

    static String readiness(int shardId) {
        // Indica se o primary da época publicada já sincronizou o backup.
        return "/tfd/shards/" + shardId + "/leader-ready";
    }

    static String epoch(int shardId) {
        // Contador persistente que aumenta em cada eleição.
        return "/tfd/shards/" + shardId + "/epoch";
    }

    static String lastLeader(int shardId) {
        // Identifica o primary anterior, que não pode participar na eleição seguinte.
        return "/tfd/shards/" + shardId + "/last-leader";
    }

    static String candidates(int shardId) {
        // Pasta dos resumos de log publicados pelos candidatos.
        return "/tfd/shards/" + shardId + "/candidates";
    }

    static String candidate(int shardId, int replicaId) {
        return candidates(shardId) + "/" + replicaId;
    }

    static String initialized(int shardId) {
        // Marca que o primary inicial do shard já foi publicado.
        return "/tfd/shards/" + shardId + "/initialized";
    }
}
