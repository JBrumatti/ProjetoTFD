package pt.tfd.coordination;

/** Indica se o novo primary já sincronizou a réplica atrasada para a época publicada. */
record LeadershipReadiness(long epoch, boolean ready) {

    byte[] encode() {
        // Guarda o estado de sincronização associado a uma época específica.
        return (epoch + ":" + ready).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    static LeadershipReadiness decode(byte[] data) {
        // Lê e valida o estado publicado antes de permitir servir pedidos.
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
