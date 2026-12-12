package pt.tfd.coordination;

/** Identidade e época publicadas no nó efémero do primary. */
public record LeadershipRecord(int replicaId, long epoch) {

    public LeadershipRecord {
        if (replicaId < 1 || epoch < 1) {
            throw new IllegalArgumentException("Identificador e época têm de ser positivos");
        }
    }

    public byte[] encode() {
        // Formato compacto usado como conteúdo do nó ZooKeeper.
        return (replicaId + ":" + epoch).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public static LeadershipRecord decode(byte[] bytes) {
        // Converte o conteúdo do nó de volta para os campos validados do registo.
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
