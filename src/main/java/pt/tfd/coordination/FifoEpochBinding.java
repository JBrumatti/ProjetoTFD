package pt.tfd.coordination;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.replication.urb.Fifo;

/**
 * Liga as mudanças de época vistas no ZooKeeper ao FIFO, que passa a rejeitar as mensagens das
 * épocas anteriores (I10).
 *
 * <p>Fica num componente à parte para o {@link ZooKeeperReplicaDirectory} não depender do
 * {@link Fifo}: quando houver um detetor de falhas sobre o ZooKeeper, essa dependência fecharia o
 * ciclo diretório → FIFO → URB → detetor → diretório. O registo acontece antes de o diretório
 * arrancar (é um {@code SmartLifecycle}), por isso nenhuma época se perde.
 */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
class FifoEpochBinding {

    FifoEpochBinding(ZooKeeperReplicaDirectory directory, Fifo fifo) {
        directory.onEpochChange(fifo::installEpoch);
    }
}
