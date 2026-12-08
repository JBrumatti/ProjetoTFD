package pt.tfd.replication.urb;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.ReplicaLocation;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class PeersResolver {

    private static final Pattern ENTRY = Pattern.compile("(\\d+)@(https?://\\S+)");

    private final List<ReplicaLocation> peers = new ArrayList<>();

    @Autowired
    public PeersResolver(ReplicaProperties replicaProperties) {
        this(replicaProperties.shardId(), replicaProperties.peers());
    }

    public PeersResolver(int myShardId, List<String> entries) {
        for (String entry : entries) {
            Matcher m = ENTRY.matcher(entry.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException(
                        "tfd.routing.primaries: '" + entry + "' não está no formato réplica@url");
            }
            ReplicaLocation peerLocation = new ReplicaLocation(myShardId, Integer.parseInt(m.group(2)), URI.create(m.group(3)));
            peers.add(peerLocation);
        }
    }

    public List<ReplicaLocation> getPeers() {
        return peers;
    }

}
