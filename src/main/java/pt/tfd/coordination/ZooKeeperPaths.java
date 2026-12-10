package pt.tfd.coordination;

final class ZooKeeperPaths {

    private ZooKeeperPaths() {
    }

    static String replica(int shardId, int replicaId) {
        return "/tfd/replicas/" + shardId + "/" + replicaId;
    }

    static String shardChildren(int shardId) {
        return "/tfd/replicas/" + shardId;
    }

    static String leader(int shardId) {
        return "/tfd/shards/" + shardId + "/leader";
    }

    static String readiness(int shardId) {
        return "/tfd/shards/" + shardId + "/leader-ready";
    }

    static String epoch(int shardId) {
        return "/tfd/shards/" + shardId + "/epoch";
    }

    static String lastLeader(int shardId) {
        return "/tfd/shards/" + shardId + "/last-leader";
    }

    static String candidates(int shardId) {
        return "/tfd/shards/" + shardId + "/candidates";
    }

    static String candidate(int shardId, int replicaId) {
        return candidates(shardId) + "/" + replicaId;
    }

    static String initialized(int shardId) {
        return "/tfd/shards/" + shardId + "/initialized";
    }
}
