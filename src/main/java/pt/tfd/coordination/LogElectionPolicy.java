package pt.tfd.coordination;

import java.util.List;
import java.util.Optional;

// Escolhe o novo primary entre os dois backups: ganha o log mais completo, mas só se o outro for
// um prefixo dele (I12). Com logs do mesmo tamanho, têm de ser iguais e ganha o menor
// identificador. Se os logs divergem, não escolhe ninguém.
final class LogElectionPolicy {

    private LogElectionPolicy() {
    }

    /**
     * Escolhe o novo primary, ou devolve vazio se não há dois backups distintos, se o primary
     * anterior está entre eles ou se os logs divergem.
     *
     * @param backups resumos dos logs dos dois backups
     * @param previousLeaderId primary anterior, que fica de fora
     */
    static Optional<ElectionDecision> choose(List<ReplicaProgress> backups, int previousLeaderId) {
        if (backups.size() != 2
                || backups.stream().anyMatch(progress -> progress.replicaId() == previousLeaderId)
                || backups.get(0).replicaId() == backups.get(1).replicaId()) {
            return Optional.empty();
        }

        ReplicaProgress first = backups.get(0);
        ReplicaProgress second = backups.get(1);
        if (first.lastSequence() == second.lastSequence()) {
            // Com o mesmo tamanho, os resumos têm de confirmar que os conteúdos também coincidem.
            if (!first.isPrefixOf(second)) {
                return Optional.empty();
            }
            return Optional.of(new ElectionDecision(
                    Math.min(first.replicaId(), second.replicaId()), first.lastSequence(), true));
        }

        ReplicaProgress longer = first.lastSequence() > second.lastSequence() ? first : second;
        ReplicaProgress shorter = longer == first ? second : first;
        // Um log maior só pode ganhar se o log menor for realmente o seu prefixo.
        if (!shorter.isPrefixOf(longer)) {
            return Optional.empty();
        }
        return Optional.of(new ElectionDecision(longer.replicaId(), longer.lastSequence(), false));
    }
}
