package pt.tfd.testsupport;

import java.time.Duration;
import java.util.Set;
import pt.tfd.domain.Catalog;
import pt.tfd.domain.TradingService;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;
import pt.tfd.routing.PrimaryResolver;
import pt.tfd.storage.Ledger;

/**
 * Só para testes: um {@link TradingService} do shard 0 com uma réplica sozinha (sem peers).
 * O URB entrega logo na difusão, por isso os testes da lógica da aplicação não dependem da rede.
 */
public final class SingleReplicaService {

    private SingleReplicaService() {
    }

    public static TradingService create(Catalog catalog, Ledger ledger, PrimaryResolver leadership) {
        Fifo fifo = new Fifo(new Urb(1, Set.of(), Set::of, (to, message) -> { }), ledger);
        return new TradingService(0, catalog, ledger, fifo, Duration.ofSeconds(1), leadership);
    }
}
