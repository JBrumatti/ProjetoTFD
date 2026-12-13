package pt.tfd.coordination;

// Estado do nó leader-ready: se o primary da época indicada já tem os backups em dia (I13).
// Guardado no ZooKeeper como "época:true" ou "época:false".
record LeadershipReadiness(long epoch, boolean ready) {

    /** Converte para o conteúdo do nó ("época:pronto"). */
    byte[] encode() {
        return (epoch + ":" + ready).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Lê o conteúdo do nó. Lança IllegalArgumentException se o formato ou a época forem inválidos.
     *
     * @param data conteúdo do nó
     */
    static LeadershipReadiness decode(byte[] data) {
        String[] parts = new String(data, java.nio.charset.StandardCharsets.UTF_8).split(":", -1);
        if (parts.length != 2 || !(parts[1].equals("true") || parts[1].equals("false"))) {
            throw new IllegalArgumentException("Estado de sincronização da liderança inválido");
        }
        try {
            long epoch = Long.parseLong(parts[0]);
            if (epoch < 1) {
                throw new IllegalArgumentException("Época de sincronização inválida");
            }
            return new LeadershipReadiness(epoch, Boolean.parseBoolean(parts[1]));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Estado de sincronização da liderança inválido", exception);
        }
    }
}
