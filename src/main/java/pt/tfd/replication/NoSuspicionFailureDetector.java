package pt.tfd.replication;

import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// Detetor usado sem coordenação: nunca suspeita de ninguém. Assim o URB só entrega quando as três
// réplicas receberam a mensagem. Se uma estiver em baixo, as escritas ficam suspensas (503) em vez
// de arriscar a uniformidade.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "false", matchIfMissing = true)
public class NoSuspicionFailureDetector implements FailureDetector {

    /** Devolve sempre o conjunto vazio. */
    @Override
    public Set<Integer> suspected() {
        return Set.of();
    }

}
