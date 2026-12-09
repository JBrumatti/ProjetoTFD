package pt.tfd.replication.urb;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;

import java.util.ArrayList;
import java.util.List;

@Component
public class MyPeersResolver {

    private final List<PeerAddress> peers = new ArrayList<>();

    @Autowired
    public MyPeersResolver(ReplicaProperties replicaProperties) {
        this(replicaProperties.peers());
    }

    public MyPeersResolver(List<String> entries) {
        for (String entry : entries)
            peers.add(PeerAddress.parse(entry));
    }

    public List<PeerAddress> getPeers() {
        return peers;
    }

}
