package pt.tfd.replication.urb;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.replication.ReplicationMessage;
import pt.tfd.storage.Ledger;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Component
public class Fifo {

    private final Urb urb;
    private final Ledger ledger;

    Map<ReplicationMessage.Key, ReplicationMessage> pendingBuffer = new ConcurrentHashMap<>();
    long next;

    private final Map<ReplicationMessage.Key, CompletableFuture<Void>> applied = new HashMap<>();

    @Autowired
    public Fifo(Urb urb, Ledger ledger) {
        this.urb = urb;
        urb.setDeliveryHandler(this::onUrbDeliver);
        this.next = ledger.lastSequence() + 1;
        this.ledger = ledger;
    }

    public CompletableFuture<Void> broadcast(ReplicationMessage message) {
        CompletableFuture<Void> f = new CompletableFuture<>();
        this.applied.put(message.key(), f);
        urb.broadcast(message);
        return f.orTimeout(10000, TimeUnit.MILLISECONDS);  // TODO: ver se deixa. caso o deliver demore muito por algum motivo
    }

    public synchronized void onUrbDeliver(ReplicationMessage message) {
        if (message.sequenceNumber() < next) return;

        pendingBuffer.put(message.key(), message);

        ReplicationMessage candidate;
        while ((candidate = bestMessageForSeq(next)) != null) { // will go through the pending, deliver and clear if the message.seq == next
            final long seq = next;

            // clears from the buffer: older messages and messages with same seq from older epochs
            pendingBuffer.keySet().removeIf(k -> k.sequenceNumber() <= seq);

            fifoDeliver(candidate);
            next++;
        }
    }

    private ReplicationMessage bestMessageForSeq(long seq) {
        ReplicationMessage best = null;
        for (ReplicationMessage m : pendingBuffer.values()) {
            if (m.sequenceNumber() == seq && (best == null || m.epoch() > best.epoch()))
                best = m;
        }
        return best;
    }

    private void fifoDeliver(ReplicationMessage message) {
        ledger.commit(message.trade());
        CompletableFuture<Void> f = applied.remove(message.key());
        if (f != null)      // only exists in the primary (who did the broadcast)
            f.complete(null);
    }
}
