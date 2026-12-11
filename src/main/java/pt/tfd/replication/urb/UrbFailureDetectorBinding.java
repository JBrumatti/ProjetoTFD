package pt.tfd.replication.urb;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.replication.ZooKeeperFailureDetector;

@Component
@ConditionalOnProperty(prefix = "tfd.replica.zookeeper", name = "enabled", havingValue = "true")
public class UrbFailureDetectorBinding {
    UrbFailureDetectorBinding(ZooKeeperFailureDetector detector, Urb urb) {
        detector.setOnChange(urb::onSuspectedChange);
    }

}
