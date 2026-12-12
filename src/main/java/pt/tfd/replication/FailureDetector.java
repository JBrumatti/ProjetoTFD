package pt.tfd.replication;

import java.util.Set;

/**
 * Diz que réplicas do shard são suspeitas de ter falhado.
 *
 * <p>Uma réplica suspeita é tratada como falhada (I22): o URB deixa de esperar por ela (I18) e
 * ignora as mensagens que ela envia. O conjunto devolvido não deve ser alterado por quem o lê.
 */
public interface FailureDetector {
    Set<Integer> suspected();
}
