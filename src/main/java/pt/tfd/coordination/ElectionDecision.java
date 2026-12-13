package pt.tfd.coordination;

// Resultado da comparação dos logs dos dois backups: quem ganha, até que entrada vai o seu log e
// se os dois backups já tinham o mesmo log (nesse caso o novo primary fica logo pronto).
record ElectionDecision(int leaderReplicaId, long leaderSequence, boolean backupsAlreadyMatch) {
}
