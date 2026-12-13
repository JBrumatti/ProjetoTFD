package pt.tfd.coordination;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Guarda a última época vista no ZooKeeper e avisa quem se registou quando aparece uma maior.
//
// As épocas só avançam: um valor igual ou menor ao já conhecido (por exemplo, uma leitura
// atrasada) é ignorado. Os avisos são feitos com o lock, por isso cada interessado recebe as
// épocas por ordem crescente, mesmo que duas threads publiquem ao mesmo tempo.
final class EpochNotifier {

    private static final Logger log = LoggerFactory.getLogger(EpochNotifier.class);

    private final List<LongConsumer> listeners = new CopyOnWriteArrayList<>();
    private long knownEpoch;                                     // protegido por "this"

    /**
     * Regista um interessado nas mudanças de época.
     *
     * @param listener recebe cada época nova
     */
    void addListener(LongConsumer listener) {
        listeners.add(listener);
    }

    /**
     * Guarda a época, se for maior que a conhecida, e avisa os interessados. Um interessado que
     * falha não impede os outros.
     *
     * @param epoch época lida
     */
    synchronized void publish(long epoch) {
        if (epoch <= knownEpoch) {
            return;
        }
        knownEpoch = epoch;
        log.info("Época {} instalada", epoch);
        for (LongConsumer listener : listeners) {
            try {
                listener.accept(epoch);
            } catch (RuntimeException exception) {
                // Um interessado com problemas não impede os outros de saberem da época.
                log.error("Falha ao instalar a época {}: {}", epoch, exception.getMessage(), exception);
            }
        }
    }

    /** Devolve a maior época vista. */
    synchronized long knownEpoch() {
        return knownEpoch;
    }
}
