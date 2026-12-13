package pt.tfd.coordination;

// Conteúdo do nó efémero do primary: identificador da réplica e época, guardados como
// "réplica:época".
public record LeadershipRecord(int replicaId, long epoch) {

    /**
     * Rejeita identificadores e épocas que não sejam positivos.
     *
     * @param replicaId réplica que é primary
     * @param epoch época
     */
    public LeadershipRecord {
        if (replicaId < 1 || epoch < 1) {
            throw new IllegalArgumentException("Identificador e época têm de ser positivos");
        }
    }

    /** Converte para o conteúdo do nó ("réplica:época"). */
    public byte[] encode() {
        return (replicaId + ":" + epoch).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Lê o conteúdo do nó. Lança IllegalArgumentException se o formato for inválido.
     *
     * @param bytes conteúdo do nó
     */
    public static LeadershipRecord decode(byte[] bytes) {
        String[] parts = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).split(":", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("Registo de liderança inválido");
        }
        try {
            return new LeadershipRecord(Integer.parseInt(parts[0]), Long.parseLong(parts[1]));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Registo de liderança inválido", exception);
        }
    }
}
