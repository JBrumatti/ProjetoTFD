package pt.tfd.communication;

import java.util.Objects;

/** Endereço TCP de uma réplica do mesmo shard. */
public record PeerAddress(int replicaId, String host, int port) {

    public PeerAddress {
        if (replicaId < 1) {
            throw new IllegalArgumentException("replicaId tem de ser positivo");
        }
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("host não pode estar vazio");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("porta TCP inválida");
        }
    }

    /** Lê a forma já usada em PEERS: {@code id@host:porta}. */
    public static PeerAddress parse(String value) {
        Objects.requireNonNull(value, "value");
        int at = value.indexOf('@');
        int colon = value.lastIndexOf(':');
        if (at <= 0 || colon <= at + 1 || colon == value.length() - 1) {
            throw new IllegalArgumentException("Peer inválido; esperado id@host:porta: " + value);
        }
        try {
            return new PeerAddress(
                    Integer.parseInt(value.substring(0, at)),
                    value.substring(at + 1, colon),
                    Integer.parseInt(value.substring(colon + 1)));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Peer inválido; esperado id@host:porta: " + value, exception);
        }
    }
}
