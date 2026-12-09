package pt.tfd.coordination;

/** Resultado da comparação dos logs dos dois backups. */
record ElectionDecision(int leaderReplicaId, long leaderSequence, boolean backupsAlreadyMatch) {
}
