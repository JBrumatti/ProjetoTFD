package pt.tfd.replication.urb;

import org.springframework.beans.factory.annotation.Autowired;
import pt.tfd.ReplicaLocation;

import java.util.List;

public class Broadcaster {

    private List<ReplicaLocation> peers;

    @Autowired
    public Broadcaster(PeersResolver peersResolver) {
        this(peersResolver.getPeers());
    }

    public Broadcaster(List<ReplicaLocation> peers) {
        this.peers = peers;
    }

    // TODO: para cada peer, mandar a mensagem. quando receber qtd minima de ACKs, retornar true
    public static boolean broadcast() {

        return true;
    }

}
