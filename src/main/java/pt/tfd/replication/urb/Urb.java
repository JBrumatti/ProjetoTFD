package pt.tfd.replication.urb;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.communication.PeerAddress;
import pt.tfd.communication.ReliableTcpChannel;
import pt.tfd.replication.FailureDetector;
import pt.tfd.replication.ReplicationMessage;

/**
 * Uniform Reliable Broadcast entre as réplicas de um shard, com detetor de falhas.
 *
 * <p>Algoritmo (decisão do grupo: entrega com detetor de falhas, sem a regra da maioria):
 * <ul>
 *   <li>ao receber {@code MSG(m)} de {@code p_k} pela primeira vez: {@code rec_by[m] = {i, k}}
 *       e difunde {@code m} às réplicas que ainda não a têm; responde sempre com {@code ACK(m)};</li>
 *   <li>ao receber {@code ACK(m)} de {@code p_k}: {@code rec_by[m] ∪= {k}};</li>
 *   <li>entrega {@code m} uma única vez quando {@code rec_by[m]} contém todas as réplicas não
 *       suspeitas pelo {@link FailureDetector}.</li>
 * </ul>
 * A retransmissão até ao ACK e a deduplicação ficam a cargo do canal (I19).
 *
 * <p>A regra só garante a uniformidade se uma réplica suspeita estiver mesmo fora do jogo. Como
 * uma sessão do ZooKeeper pode expirar com a réplica viva, uma réplica suspeita é tratada como
 * falhada (I22): o {@link #receive} ignora as suas mensagens (MSG e ACK), por isso ela não junta
 * ACKs e não entrega nada novo. Só o {@code SYNC_REQUEST} da reintegração (I16) passa à frente
 * deste filtro. Quando as suspeitas mudam, quem implementa o detetor tem de chamar
 * {@link #onSuspectedChange()}, senão as mensagens à espera da réplica que falhou nunca são
 * entregues.
 *
 * <p>Entregue não é persistido: a entrega passa a mensagem à camada FIFO, e o ACK é enviado
 * quando a mensagem é recebida, antes de qualquer gravação (questão em aberto 1).
 */
@Component
public final class Urb implements SmartLifecycle {

    /** Envio ponto a ponto, fiável e possivelmente com duplicados e fora de ordem. */
    @FunctionalInterface
    public interface Transport {
        void send(int to, ReplicationMessage message);
    }

    private static final Logger log = LoggerFactory.getLogger(Urb.class);

    private static final class MessageState {
        final ReplicationMessage message;
        final Set<Integer> recBy = new HashSet<>();
        final CompletableFuture<Void> delivered = new CompletableFuture<>();

        MessageState(ReplicationMessage message) {
            this.message = message;
        }
    }

    private final int selfId;
    private final Set<Integer> peerIds;
    private final FailureDetector failureDetector;
    private final Transport transport;
    private final ReliableTcpChannel tcpChannel;

    private volatile Consumer<ReplicationMessage> onUrbDeliver;
    private volatile Consumer<ReplicationMessage> onSync;

    private volatile boolean running;
    /** Guardado para sempre: sem isto, um MSG duplicado e atrasado seria entregue outra vez. */
    private final Map<ReplicationMessage.Key, MessageState> states = new HashMap<>();

    private long epoch;

    @Autowired
    public Urb(ReplicaProperties replicaProperties, FailureDetector failureDetector, ObjectMapper mapper) {
        this.selfId = replicaProperties.replicaId();
        this.failureDetector = failureDetector;

        Map<Integer, PeerAddress> peers = new HashMap<>();
        for (String peerStr : replicaProperties.peers()) {
            PeerAddress peer = PeerAddress.parse(peerStr);
            peers.put(peer.replicaId(), peer);
        }
        this.peerIds = Set.copyOf(peers.keySet());

        this.tcpChannel = new ReliableTcpChannel(replicaProperties.replicationPort(), bytes -> {
            ReplicationMessage message;
            try {
                message = mapper.readValue(bytes, ReplicationMessage.class);
            } catch (IOException exception) {
                // Não é retransmitível com sucesso: registar e descartar.
                log.error("Mensagem de replicação inválida descartada: {}", exception.getMessage());
                return;
            }
            receive(message);
        });
        this.transport = (to, message) -> {
            byte[] payload;
            try {
                payload = mapper.writeValueAsBytes(message);
            } catch (JsonProcessingException exception) {
                throw new UncheckedIOException(exception);
            }
            // O canal repete até ao ACK do destino; corre fora do lock do URB.
            Thread.ofVirtual().name("tfd-urb-send-" + to).start(() -> {
                try {
                    tcpChannel.send(peers.get(to), UUID.randomUUID(), payload);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            });
        };
    }

    /** Para testes e para ligar o URB a outro transporte. Não abre nenhuma porta TCP. */
    public Urb(int selfId, Set<Integer> peerIds, FailureDetector failureDetector, Transport transport) {
        if (peerIds.contains(selfId)) {
            throw new IllegalArgumentException("A própria réplica não pode estar nos peers");
        }
        this.selfId = selfId;
        this.peerIds = Set.copyOf(peerIds);
        this.failureDetector = failureDetector;
        this.transport = transport;
        this.tcpChannel = null;
    }

    public void setDeliveryHandler(Consumer<ReplicationMessage> deliveryHandler) {
        this.onUrbDeliver = deliveryHandler;
    }

    public void setSyncHandler(Consumer<ReplicationMessage> syncHandler) {
        this.onSync = syncHandler;
    }

    public int selfId() { return selfId; }

    /** Envio direto, fora do protocolo URB (usado pela transferência de estado). */
    public void send(int to, ReplicationMessage message) {
        transport.send(to, message);
    }

    /** URB_broadcast(m): a própria réplica já recebeu {@code m}. */
    public synchronized CompletableFuture<Void> broadcast(ReplicationMessage message) {
        if (message.type() != ReplicationMessage.Type.MSG || message.senderId() != selfId) {
            throw new IllegalArgumentException("Só se difundem MSG emitidas por esta réplica");
        }
        if (states.containsKey(message.key())) {
            throw new IllegalStateException("Mensagem já difundida: " + message.key());
        }
        MessageState state = new MessageState(message);
        states.put(message.key(), state);
        state.recBy.add(selfId);

        diffuse(state);
        tryDeliver(state);
        return state.delivered;
    }

    /** Receção de uma mensagem vinda do canal (ou do transporte de teste). */
    public synchronized void receive(ReplicationMessage message) {
        if (message.senderId() == selfId || !peerIds.contains(message.senderId())) {
            log.warn("Mensagem de replicação de um emissor desconhecido ignorada: {}", message.senderId());
            return;
        }

        // Transferência de estado (I13, I16): não passa pelos filtros de suspeitos e de época.
        if (message.type() == ReplicationMessage.Type.SYNC_REQUEST ||
            message.type() == ReplicationMessage.Type.SYNC_ENTRY) {

            Consumer<ReplicationMessage> handler = onSync;
            if (handler != null) {
                handler.accept(message);
            }
            return;
        }

        if (failureDetector.suspected().contains(message.senderId())) {
            log.warn("Mensagem de replicação de um emissor suspeito ignorada: {}", message.senderId());
            return;
        }

        if (message.type() == ReplicationMessage.Type.ACK) {
            MessageState state = states.get(message.key());
            if (state != null) {
                state.recBy.add(message.senderId());
                tryDeliver(state);
            }
            return;
        }

        if (message.epoch() < this.epoch) {
            log.warn("Mensagem de época passada ignorada. Sender {}, Época {}", message.senderId(), message.epoch());
            return;
        }
        MessageState state = states.get(message.key());
        if (state == null) {                      // primeira receção de m
            state = new MessageState(message);
            states.put(message.key(), state);
            state.recBy.add(selfId);
            state.recBy.add(message.senderId());
            diffuse(state);
        } else {
            state.recBy.add(message.senderId());
        }
        transport.send(message.senderId(), new ReplicationMessage(
                ReplicationMessage.Type.ACK, selfId, message.sequenceNumber(), message.epoch(), null));
        tryDeliver(state);
    }

    /** O detetor de falhas chama isto quando muda o conjunto de suspeitos. */
    public synchronized void onSuspectedChange() {
        states.values().forEach(this::tryDeliver);
    }

    private void tryDeliver(MessageState state) {
        if (state.delivered.isDone()) {
            return;
        }
        Consumer<ReplicationMessage> handler = onUrbDeliver;
        if (handler == null) {
            return;                               // ainda a arrancar; volta a ser avaliado depois
        }
        Set<Integer> trusted = new HashSet<>(peerIds);
        trusted.add(selfId);
        trusted.removeAll(failureDetector.suspected());

        if (state.recBy.containsAll(trusted)) {
            // Se a camada de cima falhar, m não fica entregue e volta a ser tentada.
            handler.accept(state.message);
            state.delivered.complete(null);
        }
    }

    private void diffuse(MessageState state) {
        ReplicationMessage m = state.message;
        ReplicationMessage mine = new ReplicationMessage(          // emissor desta retransmissão
                ReplicationMessage.Type.MSG, selfId, m.sequenceNumber(), m.epoch(), m.trade());
        Set<Integer> suspected = failureDetector.suspected();
        for (int peer : peerIds) {
            if (!state.recBy.contains(peer) && !suspected.contains(peer)) {
                transport.send(peer, mine);
            }
        }
    }

    public synchronized void installEpoch(long newEpoch) {
        if (newEpoch > epoch)
            this.epoch = newEpoch;
    }

    // ---- Ciclo de vida: o canal só abre depois de todos os beans existirem (handler registado)

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        if (tcpChannel != null) {
            try {
                tcpChannel.start();
            } catch (IOException exception) {
                throw new UncheckedIOException("Não foi possível abrir a porta de replicação", exception);
            }
        }
        running = true;
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (tcpChannel != null) {
            try {
                tcpChannel.close();
            } catch (IOException exception) {
                log.warn("Erro ao fechar a porta de replicação: {}", exception.getMessage());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
