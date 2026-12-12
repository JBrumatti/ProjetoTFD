package pt.tfd.replication;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.coordination.ReplicaProgress;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;
import pt.tfd.storage.Ledger;
import pt.tfd.storage.SequencedTrade;

@Component
public class StateTransfer {

    private final Urb urb;
    private final Fifo fifo;
    private final Ledger ledger;

    @Autowired
    public StateTransfer(Urb urb, Fifo fifo, Ledger ledger) {
        this.urb = urb;
        this.fifo = fifo;
        this.ledger = ledger;

        urb.setSyncHandler(this::onMessage);
    }

    void onMessage(ReplicationMessage m) {
        switch (m.type()) {
            case SYNC_REQUEST -> sendLogAfter(m.senderId(), m.sequenceNumber());
            case SYNC_ENTRY   -> fifo.acceptSynced(m.sequenceNumber(), m.trade());
        }
    }

    private void sendLogAfter(int to, long after) {
        for (SequencedTrade e : ledger.logEntries())
            if (e.sequence() > after)
                urb.send(
                    to,
                    new ReplicationMessage(ReplicationMessage.Type.SYNC_ENTRY, urb.selfId(), e.sequence(), fifo.installedEpoch(), e.result())
                );
    }

    /** Chamado em cada ronda do ciclo, com o progresso do líder. */
    public void catchUp(int leaderId, ReplicaProgress leader) {
        if (leaderId == urb.selfId() || ledger.lastSequence() >= leader.lastSequence())
            return;
//        if (!myLogIsPrefixOf(leader)) {
//            log.error(...); return;
//        }   // divergência

//        if (pediHaMenosDe1s())
//            return;                              // não inundar o líder

        urb.send(
            leaderId,
            new ReplicationMessage(
                    ReplicationMessage.Type.SYNC_REQUEST,
                    urb.selfId(),
                    ledger.lastSequence(),
                    fifo.installedEpoch(),
                    null
            )
        );
    }
}
