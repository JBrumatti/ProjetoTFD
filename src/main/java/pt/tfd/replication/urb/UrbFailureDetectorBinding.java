package pt.tfd.replication.urb;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.replication.ZooKeeperFailureDetector;

// Liga o detetor de falhas do ZooKeeper ao URB.
@Component
@ConditionalOnProperty(prefix = "tfd.replica.zookeeper", name = "enabled", havingValue = "true")
public class UrbFailureDetectorBinding {
    /**
     * Liga o detetor ao URB: quando os suspeitos mudam, o URB reavalia as mensagens à espera.
     *
     * @param detector detetor sobre o ZooKeeper
     * @param urb URB desta réplica
     */
    UrbFailureDetectorBinding(ZooKeeperFailureDetector detector, Urb urb) {
        detector.setOnChange(urb::onSuspectedChange);
    }

}
