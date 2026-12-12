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

/** Progresso e hashes cumulativos do log local, sem publicar os dados das contas no ZooKeeper. */
public record ReplicaProgress(int replicaId, long lastSequence, List<String> prefixDigests) {

    private static final int DIGEST_BYTES = 32;
    private static final int MAX_ZNODE_BYTES = 512 * 1024;
    private static final HexFormat HEX = HexFormat.of();

    public ReplicaProgress {
        if (replicaId < 1 || lastSequence < 0 || prefixDigests == null
                || prefixDigests.size() != lastSequence + 1
                || prefixDigests.stream().anyMatch(digest -> digest == null || digest.length() != DIGEST_BYTES * 2)) {
            throw new IllegalArgumentException("Progresso de réplica inválido");
        }
        prefixDigests = List.copyOf(prefixDigests);
    }

    public static ReplicaProgress fromLog(int replicaId, List<SequencedTrade> entries) {
        // Calcula um hash por prefixo para comparar logs sem enviar operações ao ZooKeeper.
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

    public byte[] encode() {
        // O resumo é texto simples: id, sequência final e hashes das sequências 0..N.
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

    public static ReplicaProgress decode(byte[] bytes) {
        // Valida o tamanho e o formato antes de aceitar o resumo de um candidato.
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

    public boolean isPrefixOf(ReplicaProgress other) {
        // Dois logs coincidem até ao fim deste resumo quando o hash nesse ponto é igual.
        return lastSequence <= other.lastSequence
                && prefixDigests.get(Math.toIntExact(lastSequence))
                        .equals(other.prefixDigests.get(Math.toIntExact(lastSequence)));
    }

    private static byte[] hashEntry(byte[] previous, long sequence, TradeResult result) {
        // Encadeia os dados relevantes de cada operação ao hash do prefixo anterior.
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

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível", exception);
        }
    }

    private static String canonical(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
