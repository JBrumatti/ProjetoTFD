package pt.tfd.coordination;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.storage.SequencedTrade;

// Resumo do log de uma réplica, publicado no ZooKeeper para a eleição e a reintegração compararem
// logs sem enviar as operações.
//
// - prefixDigests tem um hash por prefixo do log, da entrada 0 (log vazio) até lastSequence.
//   Cada hash encadeia o anterior com a entrada seguinte, por isso dois logs coincidem até à
//   entrada n se o hash n for igual (I12, I16).
// - O resumo cresce 65 bytes por entrada e o nó do ZooKeeper está limitado a 512 KiB: dá para
//   cerca de 8000 entradas por shard.
public record ReplicaProgress(int replicaId, long lastSequence, List<String> prefixDigests) {

    private static final int DIGEST_BYTES = 32;
    // Abaixo do limite de 1 MiB por nó do ZooKeeper.
    private static final int MAX_ZNODE_BYTES = 512 * 1024;
    private static final HexFormat HEX = HexFormat.of();

    /**
     * Valida o resumo: um hash de 64 caracteres por prefixo, de 0 a lastSequence.
     *
     * @param replicaId réplica
     * @param lastSequence última entrada do log
     * @param prefixDigests hash de cada prefixo
     */
    public ReplicaProgress {
        if (replicaId < 1 || lastSequence < 0 || prefixDigests == null
                || prefixDigests.size() != lastSequence + 1
                || prefixDigests.stream().anyMatch(digest -> digest == null || digest.length() != DIGEST_BYTES * 2)) {
            throw new IllegalArgumentException("Progresso de réplica inválido");
        }
        prefixDigests = List.copyOf(prefixDigests);
    }

    /**
     * Calcula o resumo a partir do log local. Lança IllegalStateException se o log tiver buracos.
     *
     * @param replicaId réplica
     * @param entries log por ordem de sequência
     */
    public static ReplicaProgress fromLog(int replicaId, List<SequencedTrade> entries) {
        List<String> digests = new ArrayList<>(entries.size() + 1);
        byte[] previous = sha256(new byte[0]);
        digests.add(HEX.formatHex(previous));
        long expectedSequence = 1;
        for (SequencedTrade entry : entries) {
            if (entry.sequence() != expectedSequence) {
                throw new IllegalStateException("Log local não é contíguo na sequência " + expectedSequence);
            }
            previous = hashEntry(previous, entry.sequence(), entry.result());
            digests.add(HEX.formatHex(previous));
            expectedSequence++;
        }
        return new ReplicaProgress(replicaId, entries.size(), digests);
    }

    /**
     * Converte para texto, uma linha por campo: réplica, última entrada e os hashes. Lança
     * IllegalStateException se passar o limite do nó.
     */
    public byte[] encode() {
        StringBuilder text = new StringBuilder()
                .append(replicaId).append('\n')
                .append(lastSequence).append('\n');
        prefixDigests.forEach(digest -> text.append(digest).append('\n'));
        byte[] encoded = text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.length > MAX_ZNODE_BYTES) {
            throw new IllegalStateException("Resumo do log excede o limite seguro do ZooKeeper");
        }
        return encoded;
    }

    /**
     * Lê o resumo publicado por uma réplica. Lança IllegalArgumentException se o tamanho ou o
     * formato forem inválidos.
     *
     * @param bytes conteúdo do nó
     */
    public static ReplicaProgress decode(byte[] bytes) {
        if (bytes.length > MAX_ZNODE_BYTES) {
            throw new IllegalArgumentException("Resumo do log excede o limite seguro do ZooKeeper");
        }
        String[] lines = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).split("\\n", -1);
        try {
            int replicaId = Integer.parseInt(lines[0]);
            long sequence = Long.parseLong(lines[1]);
            if (sequence < 0 || sequence > MAX_ZNODE_BYTES / (DIGEST_BYTES * 2 + 1)
                    || lines.length != sequence + 4 || !lines[lines.length - 1].isEmpty()) {
                throw new IllegalArgumentException("Resumo do log inválido");
            }
            List<String> digests = new ArrayList<>(Math.toIntExact(sequence + 1));
            for (int i = 0; i <= sequence; i++) {
                String digest = lines[i + 2];
                if (digest.length() != DIGEST_BYTES * 2) {
                    throw new IllegalArgumentException("Hash do log inválido");
                }
                HEX.parseHex(digest);
                digests.add(digest);
            }
            return new ReplicaProgress(replicaId, sequence, digests);
        } catch (IndexOutOfBoundsException | NumberFormatException exception) {
            throw new IllegalArgumentException("Resumo do log inválido", exception);
        }
    }

    /**
     * Diz se este log é um prefixo do outro (ou igual): o outro é pelo menos tão longo e o hash na
     * última entrada deste coincide.
     *
     * @param other resumo do outro log
     */
    public boolean isPrefixOf(ReplicaProgress other) {
        return lastSequence <= other.lastSequence
                && prefixDigests.get(Math.toIntExact(lastSequence))
                        .equals(other.prefixDigests.get(Math.toIntExact(lastSequence)));
    }

    /**
     * Calcula o hash do prefixo seguinte: SHA-256 do hash anterior com os campos da entrada.
     *
     * @param previous hash do prefixo anterior
     * @param sequence número da entrada
     * @param result operação
     */
    private static byte[] hashEntry(byte[] previous, long sequence, TradeResult result) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeLong(sequence);
                output.writeUTF(result.tradeId());
                output.writeUTF(result.requestId());
                output.writeLong(result.userId());
                output.writeUTF(result.side().name());
                output.writeUTF(result.symbol());
                output.writeLong(result.quantity());
                output.writeUTF(canonical(result.price()));
                output.writeUTF(canonical(result.total()));
                output.writeUTF(canonical(result.balance()));
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(previous);
            return digest.digest(bytes.toByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível calcular o resumo do log", exception);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível", exception);
        }
    }

    /**
     * Calcula o SHA-256.
     *
     * @param input dados
     */
    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível", exception);
        }
    }

    /**
     * Escreve o valor sem zeros à direita, para 10.0 e 10.00 darem o mesmo hash.
     *
     * @param value valor em dinheiro
     */
    private static String canonical(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
