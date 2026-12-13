package pt.tfd.communication;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Endereço TCP de uma réplica do mesmo shard.
public record PeerAddress(int replicaId, String host, int port) {

    /**
     * Rejeita identificadores não positivos, hosts vazios e portas fora de 1-65535.
     *
     * @param replicaId identificador da réplica no shard
     * @param host nome ou IP
     * @param port porta de replicação
     */
    public PeerAddress {
        if (replicaId < 1) {
            throw new IllegalArgumentException("replicaId tem de ser positivo");
        }
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("host não pode estar vazio");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Porta TCP inválida");
        }
    }

    /**
     * Lê um endereço no formato usado em PEERS: id@host:porta.
     *
     * @param value texto a ler
     */
    public static PeerAddress parse(String value) {

        Pattern regex = Pattern.compile("(\\d+)@([^:@\\s]+):(\\d{1,5})");

        Matcher m = regex.matcher(value.strip());

        if (!m.matches()) {
            throw new IllegalArgumentException(
                    "PEERS: '" + value + "' não está no formato réplica@host:porta");
        }

        int replicaId = Integer.parseInt(m.group(1));
        String host = m.group(2);
        int port = Integer.parseInt(m.group(3));

        if (port > 65535) {
            throw new IllegalArgumentException("PEERS: porta inválida em '" + value + "'");
        }

        return new PeerAddress(replicaId, host, port);
    }
}
