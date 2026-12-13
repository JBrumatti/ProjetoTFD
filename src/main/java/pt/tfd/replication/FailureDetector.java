package pt.tfd.replication;

import java.util.Set;

// Diz que réplicas do shard são suspeitas de ter falhado. Uma réplica suspeita é tratada como
// falhada (I22): o URB deixa de esperar por ela (I18) e ignora as mensagens que ela envia.
public interface FailureDetector {
    /** Devolve os identificadores das réplicas suspeitas. Quem lê não deve alterar o conjunto. */
    Set<Integer> suspected();
}
