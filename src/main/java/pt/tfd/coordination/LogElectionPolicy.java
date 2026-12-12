package pt.tfd.coordination;

import java.util.List;
import java.util.Optional;

/** Escolhe o log mais completo e só aceita diferenças que sejam prefixos válidos. */
final class LogElectionPolicy {

    private LogElectionPolicy() {
    }

    static Optional<ElectionDecision> choose(List<ReplicaProgress> backups, int previousLeaderId) {
        // Exige os dois backups válidos; o primary anterior fica excluído desta comparação.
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
