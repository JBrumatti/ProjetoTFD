package pt.tfd.replication;

import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Detetor provisório que nunca suspeita de ninguém, até existir o detetor sobre o ZooKeeper.
 *
 * <p>Com ele, o URB só entrega quando as três réplicas receberam a mensagem: se uma réplica
 * estiver em baixo, as escritas ficam suspensas (503) em vez de arriscar a uniformidade.
 */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "false", matchIfMissing = true)
public class NoSuspicionFailureDetector implements FailureDetector {

    @Override
    public Set<Integer> suspected() {
        return Set.of();
    }

}
