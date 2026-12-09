package pt.tfd.coordination;

import java.util.List;
import java.util.OptionalInt;

/** Política segura até existir comparação de prefixos para logs não vazios. */
final class LogElectionPolicy {

    private LogElectionPolicy() {
    }

    static OptionalInt choose(List<ReplicaProgress> backups, int previousLeaderId) {
        if (backups.size() != 2
                || backups.stream().anyMatch(progress -> progress.replicaId() == previousLeaderId)
                || backups.stream().anyMatch(progress -> progress.lastSequence() != 0)) {
            return OptionalInt.empty();
        }
        return backups.stream()
                .mapToInt(ReplicaProgress::replicaId)
                .min();
    }
}
