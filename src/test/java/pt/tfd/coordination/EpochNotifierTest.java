package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.TradingDataProperties;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;
import pt.tfd.storage.InMemoryLedger;

class EpochNotifierTest {

    @Test
    void avisaSoQuandoAEpocaAvanca() {
        EpochNotifier notifier = new EpochNotifier();
        List<Long> seen = new ArrayList<>();
        notifier.addListener(seen::add);

        notifier.publish(1);
        notifier.publish(1);          // a mesma época lida na ronda seguinte
        notifier.publish(3);          // saltou a 2 entre duas leituras
        notifier.publish(2);          // leitura atrasada

        assertThat(seen).containsExactly(1L, 3L);
        assertThat(notifier.knownEpoch()).isEqualTo(3);
    }

    @Test
    void umInteressadoComErroNaoImpedeOsOutros() {
        EpochNotifier notifier = new EpochNotifier();
        List<Long> seen = new ArrayList<>();
        notifier.addListener(epoch -> {
            throw new IllegalStateException("falhou");
        });
        notifier.addListener(seen::add);

        notifier.publish(2);

        assertThat(seen).containsExactly(2L);
    }

    @Test
    void instalaAEpocaNoFifo() {                                   // I10
        InMemoryLedger ledger = new InMemoryLedger(0, List.of(
                new TradingDataProperties.AccountSeed(42, new BigDecimal("1000.00"))));
        Fifo fifo = new Fifo(new Urb(1, Set.of(), Set::of, (to, message) -> { }), ledger);
        EpochNotifier notifier = new EpochNotifier();
        notifier.addListener(fifo::installEpoch);

        notifier.publish(2);
        notifier.publish(1);          // ignorada: o FIFO não recua

        assertThat(fifo.installedEpoch()).isEqualTo(2);
    }
}
