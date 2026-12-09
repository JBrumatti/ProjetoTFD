package pt.tfd.coordination;

/** Progresso persistido anunciado por uma réplica candidata à liderança. */
public record ReplicaProgress(int replicaId, long lastSequence) {

    public ReplicaProgress {
        if (replicaId < 1 || lastSequence < 0) {
            throw new IllegalArgumentException("Progresso de réplica inválido");
        }
    }

    public byte[] encode() {
        return Long.toString(lastSequence).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public static ReplicaProgress decode(int replicaId, byte[] bytes) {
        try {
            return new ReplicaProgress(replicaId,
                    Long.parseLong(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Progresso de réplica inválido", exception);
        }
    }
}
