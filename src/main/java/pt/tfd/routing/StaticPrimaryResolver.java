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

/**
 * Primary inicial por shard, lido da configuração ({@code tfd.routing.primaries}). Também serve
 * de bootstrap para o primeiro registo no ZooKeeper.
 *
 * <p><b>Provisório:</b> enquanto não houver coordenação nem failover, o primary de cada shard
 * não muda. Será substituído por uma implementação que lê a liderança do ZooKeeper.
 *
 * <p>Uma configuração mal escrita ou sem todos os shards impede o arranque, em vez de só falhar
 * no primeiro pedido.
 */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "false", matchIfMissing = true)
public class StaticPrimaryResolver implements PrimaryResolver {

    private static final Pattern ENTRY = Pattern.compile("(\\d+)=(\\d+)@(https?://\\S+)");

    private final Map<Integer, PrimaryLocation> primaries;

    @Autowired
    public StaticPrimaryResolver(RoutingProperties routing) {
        this(routing.primaries());
    }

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

    @Override
    public PrimaryLocation primaryOf(int shardId) {
        PrimaryLocation location = primaries.get(shardId);
        if (location == null) {
            throw new ShardUnavailableException("primary do shard " + shardId + " desconhecido");
        }
        return location;
    }

    @Override
    public void assertLocalLeadership() {
        throw new ShardUnavailableException(
                "a coordenação estática não comprova duas réplicas sincronizadas; escritas suspensas");
    }
}
