package pt.tfd.testsupport;

import pt.tfd.routing.PrimaryLocation;
import pt.tfd.routing.PrimaryResolver;

/**
 * Resolvedor só para testes: delega a localização do primary e <b>autoriza sempre</b> as escritas
 * locais.
 *
 * <p>Serve para testar a API, o encaminhamento e a lógica da aplicação sem coordenação nem
 * replicação. Em produção, {@link pt.tfd.routing.StaticPrimaryResolver} recusa as escritas porque
 * não consegue provar duas réplicas sincronizadas (I14), e
 * {@link pt.tfd.coordination.ZooKeeperPrimaryResolver} verifica a liderança no ZooKeeper (I11).
 * Esta classe nunca pode passar para {@code src/main}.
 */
public final class WritesAllowedResolver implements PrimaryResolver {

    private final PrimaryResolver routing;

    /** @param routing resolvedor usado para localizar o primary de cada shard */
    public WritesAllowedResolver(PrimaryResolver routing) {
        this.routing = routing;
    }

    /** Para testes que não encaminham pedidos: localizar um primary é um erro do teste. */
    public static WritesAllowedResolver withoutRouting() {
        return new WritesAllowedResolver(shardId -> {
            throw new UnsupportedOperationException("Este teste não encaminha pedidos");
        });
    }

    @Override
    public PrimaryLocation primaryOf(int shardId) {
        return routing.primaryOf(shardId);
    }

    @Override
    public void assertLocalLeadership() {
        // Autorizado: os testes que usam esta classe não testam a liderança.
    }
}
