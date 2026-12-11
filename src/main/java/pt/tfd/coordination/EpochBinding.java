package pt.tfd.coordination;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;

/**
 * Liga as mudanças de época vistas no ZooKeeper ao FIFO e Urb, que passam a rejeitar as mensagens das
 * épocas anteriores (I10).
 *
 * <p>Fica num componente à parte para o {@link ZooKeeperReplicaDirectory} não depender do
 * {@link Fifo}/{@link Urb}: quando houver um detetor de falhas sobre o ZooKeeper, essa dependência fecharia o
 * ciclo diretório → FIFO → URB → detetor → diretório. O registo acontece antes de o diretório
 * arrancar (é um {@code SmartLifecycle}), por isso nenhuma época se perde.
 */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
class EpochBinding {

    EpochBinding(ZooKeeperReplicaDirectory directory, Fifo fifo, Urb urb) {
        directory.onEpochChange(urb::installEpoch);
        directory.onEpochChange(fifo::installEpoch);
    }
}
