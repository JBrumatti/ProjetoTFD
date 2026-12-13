package pt.tfd.replication.urb;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;

import java.util.ArrayList;
import java.util.List;

// Endereços dos outros membros do shard, lidos de PEERS.
@Component
public class MyPeersResolver {

    private final List<PeerAddress> peers = new ArrayList<>();

    /**
     * Lê os pares da configuração (usado pelo Spring).
     *
     * @param replicaProperties configuração desta réplica
     */
    @Autowired
    public MyPeersResolver(ReplicaProperties replicaProperties) {
        this(replicaProperties.peers());
    }

    /**
     * Lê os pares no formato id@host:porta.
     *
     * @param entries uma entrada por par
     */
    public MyPeersResolver(List<String> entries) {
        for (String entry : entries)
            peers.add(PeerAddress.parse(entry));
    }

    /** Devolve os endereços dos pares. */
    public List<PeerAddress> getPeers() {
        return peers;
    }

}
