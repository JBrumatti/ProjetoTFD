package pt.tfd.replication.urb;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.replication.ReplicationMessage;
import pt.tfd.storage.Ledger;

/**
 * Camada FIFO sobre o {@link Urb}: entrega as entradas do log pela ordem do número de sequência.
 *
 * <p>Só o primary difunde, por isso basta um contador {@code next} para o shard (em vez de um por
 * emissor). A sequência é global e continua entre épocas (questão 3, decidida pelo grupo).
 * <ul>
 *   <li><b>I3/I4</b>: a entrada {@code s} só é aplicada depois de {@code s - 1}, igual em todas
 *       as réplicas; o {@code my_seq} é atribuído aqui, nunca reutilizado;</li>
 *   <li><b>I10</b>: mensagens de épocas anteriores à instalada são rejeitadas;</li>
 *   <li>entregue não é persistido: a entrega FIFO chama {@link Ledger#commit}, que persiste.</li>
 * </ul>
 */
@Component
public class Fifo {

    private final Urb urb;
    private final Ledger ledger;

    // Protegidos por "this".
    private final Map<Long, ReplicationMessage> pending = new HashMap<>();    // mensagens pendentes devido ao sequence number
    private long next;
    private long mySeq;
    private long epoch;

    // escritas à espera de serem aplicadas (pro primary)
    private final Map<ReplicationMessage.Key, CompletableFuture<Long>> waiting = new ConcurrentHashMap<>();

    public Fifo(Urb urb, Ledger ledger) {
        this.urb = urb;
        this.ledger = ledger;
        this.next = ledger.lastSequence() + 1;
        this.mySeq = ledger.lastSequence();
        urb.setDeliveryHandler(this::onUrbDeliver);
    }

    /**
     * FIFO_broadcast: atribui o próximo número de sequência e difunde a operação.
     *
     * @return completa com a sequência quando a operação foi entregue e persistida nesta réplica
     */
    public CompletableFuture<Long> broadcast(TradeResult trade) {
        CompletableFuture<Long> applied = new CompletableFuture<>();    // future que o TradingService vai esperar
        ReplicationMessage message;
        synchronized (this) {
            long seq = Math.max(mySeq, next - 1) + 1;    // um novo primary continua o log
            mySeq = seq;
            message = new ReplicationMessage(ReplicationMessage.Type.MSG, urb.selfId(), seq, epoch, trade);
            waiting.put(message.key(), applied);
        }
        // Fora do lock: o URB chama onUrbDeliver com o seu lock, e a ordem tem de ser sempre URB → FIFO.
        urb.broadcast(message);
        return applied;
    }

    /** Há escritas difundidas por esta réplica que ainda não foram aplicadas localmente. */
    public synchronized boolean hasUndeliveredBroadcasts() {
        return mySeq >= next;
    }

    public synchronized long installedEpoch() {
        return epoch;
    }

    /** Instala uma época nova. As mensagens de épocas anteriores passam a ser rejeitadas (I10). */
    public synchronized void installEpoch(long newEpoch) {
        if (newEpoch < epoch) {
            throw new IllegalArgumentException("Época " + newEpoch + " anterior à instalada " + epoch);
        }
        if (newEpoch == epoch) {
            return;
        }
        epoch = newEpoch;
        pending.values().removeIf(message -> message.epoch() < newEpoch);
        mySeq = Math.min(mySeq, next - 1);           // as difusões da época antiga já não contam
        waiting.forEach((key, future) -> {
            if (key.epoch() < newEpoch) {
                future.completeExceptionally(new ShardUnavailableException(
                        "a época mudou antes de a operação ser replicada"));
            }
        });
        waiting.keySet().removeIf(key -> key.epoch() < newEpoch);
    }

    /** Chamado pelo URB, uma vez por mensagem, com o lock do URB. */
    synchronized void onUrbDeliver(ReplicationMessage message) {
        if (message.epoch() < epoch || message.sequenceNumber() < next) {
            return;                                   // época antiga (I10) ou já aplicada
        }
        // Para a mesma posição, fica a mensagem da época mais recente.
        pending.merge(message.sequenceNumber(), message,
                (current, candidate) -> candidate.epoch() > current.epoch() ? candidate : current);

        applyReadyMessages();
    }

    private void applyReadyMessages() {
        ReplicationMessage candidate;
        while ((candidate = pending.get(next)) != null) {
            if (ledger.lastSequence() != next - 1) {
                throw new IllegalStateException("Log local divergente: esperada a entrada " + next
                        + " mas o armazenamento está em " + ledger.lastSequence());
            }
            // Se o commit falhar, a entrada fica em pending e next não avança: nunca se salta.
            ledger.commit(candidate.trade());
            pending.remove(next);
            CompletableFuture<Long> applied = waiting.remove(candidate.key());
            long delivered = next++;
            if (applied != null) {
                applied.complete(delivered);
            }
        }
    }

    public synchronized void acceptSynced(long seq, TradeResult trade) {
        if (seq < next)
            return;

        pending.put(seq, new ReplicationMessage(ReplicationMessage.Type.MSG, -1, seq, epoch, trade));
        applyReadyMessages();
    }
}
