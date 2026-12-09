package pt.tfd.replication.urb;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;
import pt.tfd.communication.ReliableTcpChannel;
import pt.tfd.replication.FailureDetector;
import pt.tfd.replication.ReplicationMessage;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

@Component
public final class Urb {

    private static final class MessageState {
        final ReplicationMessage message;
        final Set<Integer> recBy = new HashSet<>();
        final CompletableFuture<Void> delivered = new CompletableFuture<>();

        MessageState(ReplicationMessage message) { this.message = message; }
    }

    private final int selfId;
    private final Map<Integer, PeerAddress> peers;
    private final ObjectMapper mapper;
    private final ReliableTcpChannel tcpChannel;
    private final FailureDetector failureDetector;
    private Consumer<ReplicationMessage> onUrbDeliver;
    private final Map<ReplicationMessage.Key, MessageState> states = new HashMap<>();

    @Autowired
    public Urb(ReplicaProperties replicaProperties, FailureDetector failureDetector, ObjectMapper mapper) {

        this.failureDetector = failureDetector;
        this.selfId = replicaProperties.replicaId();

        this.peers = new HashMap<>();
        for (String peerStr : replicaProperties.peers()) {
            PeerAddress peer = PeerAddress.parse(peerStr);
            peers.put(peer.replicaId(), peer);
        }

        this.mapper = mapper;
        this.tcpChannel = new ReliableTcpChannel(replicaProperties.replicationPort(), this::onBytesReceived);
    }

    @PostConstruct
    void start() throws IOException {
        tcpChannel.start();
    }

    @PreDestroy
    void stop() throws IOException { tcpChannel.close(); }

    public void setDeliveryHandler(Consumer<ReplicationMessage> deliveryHandler) {
        this.onUrbDeliver = deliveryHandler;
    }

    public synchronized CompletableFuture<Void> broadcast(ReplicationMessage message) {
        var key = message.key();

        MessageState state = new MessageState(message);
        states.put(key, state);
        state.recBy.add(selfId);

        diffuse(state);
        deliverIfReady(state);

        return state.delivered;
    }

    private void onBytesReceived(byte[] bytes) {
        try {
            onMessageReceived(mapper.readValue(bytes, ReplicationMessage.class));
        } catch (IOException ignored) {
        }
    }

    private synchronized void onMessageReceived(ReplicationMessage message) {
        if (message.type() == ReplicationMessage.Type.ACK) {        // if message received was an ACK
            MessageState s = states.get(message.key());
            if (s == null) return;
            s.recBy.add(message.senderId());
            deliverIfReady(s);
            return;
        }

        MessageState s = states.get(message.key());
        if (s == null) {                          // first reception of the message
            s = new MessageState(message);
            states.put(message.key(), s);
            s.recBy.add(selfId);
            s.recBy.add(message.senderId());
            diffuse(s);
        } else {
            s.recBy.add(message.senderId());
        }
        send(message.senderId(),        // sends the ACK
            new ReplicationMessage(
                ReplicationMessage.Type.ACK, selfId, message.sequenceNumber(), message.epoch(), message.trade()
            )
        );
        deliverIfReady(s);
    }

    private void deliverIfReady(MessageState s) {
        if (s.delivered.isDone())
            return;

        Set<Integer> trusted = new HashSet<>(peers.keySet());
        trusted.add(selfId);
        trusted.removeAll(failureDetector.suspected());

        if (s.recBy.containsAll(trusted)) {
            onUrbDeliver.accept(s.message);
            s.delivered.complete(null);
        }
    }

    private void send(int to, ReplicationMessage message) {
        Thread.ofVirtual().start(() -> {
            try {
                tcpChannel.send(peers.get(to), UUID.randomUUID(), mapper.writeValueAsBytes(message));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private void diffuse(MessageState s) {
        ReplicationMessage m = s.message;

        ReplicationMessage myMessage = new ReplicationMessage(      // changes the sender id to this process' id
                ReplicationMessage.Type.MSG,
                selfId,
                m.sequenceNumber(),
                m.epoch(),
                m.trade()
        );

        for (int i : peers.keySet()) {
            if (!s.recBy.contains(i) && !failureDetector.suspected().contains(i))
                send(i, myMessage);
        }
    }

    // TODO: when FailureDetector is implemented, it should call this
    synchronized void onSuspectedChange() {
        states.values().forEach(this::deliverIfReady);
    }

}

