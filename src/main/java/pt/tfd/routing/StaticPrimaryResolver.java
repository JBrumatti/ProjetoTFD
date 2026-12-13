package pt.tfd.routing;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.tfd.domain.ShardMath;
import pt.tfd.domain.exception.ShardUnavailableException;

// Primary fixo por shard, lido de tfd.routing.primaries. Tem dois usos:
//
// - Sem coordenação (tfd.coordination.enabled=false): encaminha as leituras, mas as escritas
//   ficam suspensas, porque sem ZooKeeper não há prova de liderança (I11, I14).
// - Com coordenação: o ZooKeeperReplicaDirectory usa-o só para saber que réplica publica a
//   primeira liderança de cada shard. A partir daí manda o ZooKeeper.
//
// Uma configuração mal escrita ou sem todos os shards impede o arranque, em vez de só falhar no
// primeiro pedido.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "false", matchIfMissing = true)
public class StaticPrimaryResolver implements PrimaryResolver {

    private static final Pattern ENTRY = Pattern.compile("(\\d+)=(\\d+)@(https?://\\S+)");

    private final Map<Integer, PrimaryLocation> primaries;

    /**
     * Lê os primaries da configuração (usado pelo Spring).
     *
     * @param routing configuração do encaminhamento
     */
    @Autowired
    public StaticPrimaryResolver(RoutingProperties routing) {
        this(routing.primaries());
    }

    /**
     * Lê os primaries no formato shard=réplica@url. Lança IllegalArgumentException se uma entrada
     * está mal escrita, repetida ou falta um shard.
     *
     * @param entries uma entrada por shard
     */
    public StaticPrimaryResolver(List<String> entries) {
        Map<Integer, PrimaryLocation> parsed = new HashMap<>();
        for (String entry : entries) {
            Matcher m = ENTRY.matcher(entry.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException(
                        "tfd.routing.primaries: '" + entry + "' não está no formato shard=réplica@url");
            }
            int shard = Integer.parseInt(m.group(1));
            var location = new PrimaryLocation(shard, Integer.parseInt(m.group(2)), URI.create(m.group(3)));
            if (parsed.put(shard, location) != null) {
                throw new IllegalArgumentException("tfd.routing.primaries: shard " + shard + " repetido");
            }
        }
        for (int shard = 0; shard < ShardMath.SHARD_COUNT; shard++) {
            if (!parsed.containsKey(shard)) {
                throw new IllegalArgumentException("tfd.routing.primaries: falta o primary do shard " + shard);
            }
        }
        this.primaries = Map.copyOf(parsed);
    }

    /**
     * Devolve o primary configurado para o shard.
     *
     * @param shardId shard
     */
    @Override
    public PrimaryLocation primaryOf(int shardId) {
        PrimaryLocation location = primaries.get(shardId);
        if (location == null) {
            throw new ShardUnavailableException("primary do shard " + shardId + " desconhecido");
        }
        return location;
    }

    /**
     * Recusa sempre: sem ZooKeeper não há prova de liderança, por isso as escritas ficam suspensas.
     */
    @Override
    public void assertLocalLeadership() {
        throw new ShardUnavailableException(
                "a coordenação estática não comprova duas réplicas sincronizadas; escritas suspensas");
    }
}
