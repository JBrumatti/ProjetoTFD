package pt.tfd.replication.urb;

import org.springframework.stereotype.Component;
import pt.tfd.replication.ZooKeeperFailureDetector;

@Component
public class UrbFailureDetectorBinding {
    UrbFailureDetectorBinding(ZooKeeperFailureDetector detector, Urb urb) {
        detector.setOnChange(urb::onSuspectedChange);
    }

}
