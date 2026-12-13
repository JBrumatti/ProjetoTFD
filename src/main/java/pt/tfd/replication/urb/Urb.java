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

// Uniform Reliable Broadcast entre as réplicas de um shard, com detetor de falhas (decisão do
// grupo: entrega com detetor de falhas, sem a regra da maioria).
//
// - Ao receber MSG(m) de p_k pela primeira vez: rec_by[m] = {i, k} e difunde m às réplicas que
//   ainda não a têm. Responde sempre com ACK(m).
// - Ao receber ACK(m) de p_k: junta k a rec_by[m].
// - Entrega m uma única vez quando rec_by[m] contém todas as réplicas não suspeitas.
// - A retransmissão até ao ACK e a deduplicação ficam a cargo do canal TCP (I19).
//
// A regra só garante a uniformidade se uma réplica suspeita estiver mesmo fora do jogo. Como uma
// sessão do ZooKeeper pode expirar com a réplica viva, uma réplica suspeita é tratada como falhada
// (I22): as suas MSG e ACK são ignoradas, por isso ela não junta ACKs nem entrega nada novo. Só as
// mensagens da transferência de estado (SYNC_REQUEST e SYNC_ENTRY, I16) passam à frente deste
// filtro. Quando as suspeitas mudam, alguém tem de chamar onSuspectedChange, senão as mensagens à
// espera da réplica que falhou nunca são entregues.
//
// Entregue não é persistido: a entrega passa a mensagem ao FIFO, que grava. O ACK é enviado quando
// a mensagem é recebida, antes de qualquer gravação.
@Component
public final class Urb implements SmartLifecycle {

    // Envio ponto a ponto, fiável, possivelmente com duplicados e fora de ordem.
    @FunctionalInterface
    public interface Transport {
        /**
         * Envia a mensagem a uma réplica.
         *
         * @param to réplica de destino
         * @param message mensagem
         */
        void send(int to, ReplicationMessage message);
    }

    private static final Logger log = LoggerFactory.getLogger(Urb.class);

    private static final class MessageState {
        final ReplicationMessage message;
        final Set<Integer> recBy = new HashSet<>();
        final CompletableFuture<Void> delivered = new CompletableFuture<>();

        /**
         * Cria o estado de uma mensagem ainda não entregue.
         *
         * @param message mensagem
         */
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
    // Guardado para sempre: sem isto, um MSG duplicado e atrasado seria entregue outra vez.
    private final Map<ReplicationMessage.Key, MessageState> states = new HashMap<>();

    private long epoch;

    /**
     * Cria o URB sobre o canal TCP, com os pares de PEERS. A porta só abre em start.
     *
     * @param replicaProperties configuração desta réplica
     * @param failureDetector diz que réplicas são suspeitas
     * @param mapper converte as mensagens de e para JSON
     */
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

    /**
     * Cria o URB sobre outro transporte, sem abrir nenhuma porta TCP (usado nos testes).
     *
     * @param selfId identificador desta réplica
     * @param peerIds os outros membros do shard
     * @param failureDetector diz que réplicas são suspeitas
     * @param transport envio das mensagens
     */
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

    /**
     * Regista quem recebe as mensagens entregues (o FIFO).
     *
     * @param deliveryHandler recebe cada mensagem entregue
     */
    public void setDeliveryHandler(Consumer<ReplicationMessage> deliveryHandler) {
        this.onUrbDeliver = deliveryHandler;
    }

    /**
     * Regista quem trata as mensagens da transferência de estado.
     *
     * @param syncHandler recebe as mensagens SYNC
     */
    public void setSyncHandler(Consumer<ReplicationMessage> syncHandler) {
        this.onSync = syncHandler;
    }

    /** Devolve o identificador desta réplica. */
    public int selfId() { return selfId; }

    /**
     * Envio direto, fora do protocolo URB, usado pela transferência de estado.
     *
     * @param to réplica de destino
     * @param message mensagem
     */
    public void send(int to, ReplicationMessage message) {
        transport.send(to, message);
    }

    /**
     * URB_broadcast(m): marca m como recebida por esta réplica, difunde-a e devolve uma future que
     * completa quando m for entregue.
     *
     * @param message MSG emitida por esta réplica
     */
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

    /**
     * Trata uma mensagem vinda do canal (ou do transporte de teste).
     *
     * @param message mensagem recebida
     */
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

    /** Reavalia todas as mensagens à espera. Chamado quando muda o conjunto de suspeitos. */
    public synchronized void onSuspectedChange() {
        states.values().forEach(this::tryDeliver);
    }

    /**
     * Entrega a mensagem se todas as réplicas não suspeitas já a receberam.
     *
     * @param state estado da mensagem
     */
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

    /**
     * Reenvia a mensagem, como emissor, às réplicas que ainda não a têm e não são suspeitas.
     *
     * @param state estado da mensagem
     */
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

    /**
     * Passa a rejeitar MSG de épocas anteriores. Nunca recua.
     *
     * @param newEpoch época nova
     */
    public synchronized void installEpoch(long newEpoch) {
        if (newEpoch > epoch)
            this.epoch = newEpoch;
    }

    // ---- Ciclo de vida: o canal só abre depois de todos os beans existirem (handler registado)

    /**
     * Abre a porta de replicação. O Spring chama-o depois de criar todos os beans, para o FIFO já
     * estar registado.
     */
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

    /** Fecha a porta de replicação. */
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

    /** Diz se o URB está a correr. */
    @Override
    public boolean isRunning() {
        return running;
    }
}
