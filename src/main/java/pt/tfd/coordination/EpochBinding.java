package pt.tfd.coordination;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;

// Liga as mudanças de época vistas no ZooKeeper ao URB e ao FIFO, que passam a rejeitar as
// mensagens das épocas anteriores (I10). O registo é feito ao criar o bean, antes de o diretório
// arrancar (é um SmartLifecycle), por isso nenhuma época se perde.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
class EpochBinding {

    /**
     * Regista o URB e o FIFO como interessados nas mudanças de época.
     *
     * @param directory diretório ZooKeeper
     * @param fifo camada FIFO
     * @param urb URB
     */
    EpochBinding(ZooKeeperReplicaDirectory directory, Fifo fifo, Urb urb) {
        directory.onEpochChange(urb::installEpoch);
        directory.onEpochChange(fifo::installEpoch);
    }
}
