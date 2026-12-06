package pt.tfd.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.domain.TradingDataProperties;

class InMemoryLedgerTest {

    private static final List<TradingDataProperties.AccountSeed> SEEDS = List.of(
            new TradingDataProperties.AccountSeed(1, new BigDecimal("10")),
            new TradingDataProperties.AccountSeed(2, new BigDecimal("20")),
            new TradingDataProperties.AccountSeed(3, new BigDecimal("30")));

    private static TradeResult result(long userId, Side side, long qty, String balance, String requestId) {
        return new TradeResult(userId + "-x", requestId, userId, side, "ACME", qty,
                BigDecimal.ONE, BigDecimal.valueOf(qty), new BigDecimal(balance));
    }

    @Test
    void loadsOnlyAccountsOfItsShard() {
        InMemoryLedger shard1 = new InMemoryLedger(1, SEEDS);

        assertThat(shard1.portfolio(1)).isPresent();
        assertThat(shard1.portfolio(3)).isPresent();
        assertThat(shard1.portfolio(2)).isEmpty();
    }

    @Test
    void rejectsDuplicateSeeds() {
        var seeds = List.of(SEEDS.get(0), SEEDS.get(0));
        assertThatThrownBy(() -> new InMemoryLedger(1, seeds)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void commitRefusesNegativePositionAndLeavesStateUnchanged() { // I2, I5
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);

        assertThatThrownBy(() -> ledger.commit(result(1, Side.SELL, 1, "11", "r1")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.portfolio(1).orElseThrow().balance()).isEqualByComparingTo("10");
        assertThat(ledger.trades(1)).isEmpty();
        assertThat(ledger.findByRequestId(1, "r1")).isEmpty();
        assertThat(ledger.lastSequence()).isZero();
    }

    @Test
    void commitRefusesNegativeBalance() { // I5
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);
        assertThatThrownBy(() -> ledger.commit(result(1, Side.BUY, 11, "-1", "r1")))
                .isInstanceOf(IllegalStateException.class);
        assertUnchanged(ledger);
    }

    @Test
    void commitRefusesResultComputedOnStaleBalance() { // I4, I8
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);
        ledger.commit(result(1, Side.BUY, 6, "4", "r1"));

        // Calculada sobre o saldo antigo (10): o saldo certo seria 4 - 6 = -2.
        assertThatThrownBy(() -> ledger.commit(result(1, Side.BUY, 6, "4", "r2")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.portfolio(1).orElseThrow().balance()).isEqualByComparingTo("4");
        assertThat(ledger.portfolio(1).orElseThrow().positions()).containsEntry("ACME", 6L);
        assertThat(ledger.lastSequence()).isEqualTo(1);
    }

    @Test
    void commitRefusesWrongTotal() {
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);
        TradeResult bad = new TradeResult("1-1", "r1", 1, Side.BUY, "ACME", 2,
                BigDecimal.ONE, BigDecimal.ONE, new BigDecimal("9"));

        assertThatThrownBy(() -> ledger.commit(bad)).isInstanceOf(IllegalStateException.class);
        assertUnchanged(ledger);
    }

    private static void assertUnchanged(InMemoryLedger ledger) {
        assertThat(ledger.portfolio(1).orElseThrow().balance()).isEqualByComparingTo("10");
        assertThat(ledger.portfolio(1).orElseThrow().positions()).isEmpty();
        assertThat(ledger.trades(1)).isEmpty();
        assertThat(ledger.findByRequestId(1, "r1")).isEmpty();
        assertThat(ledger.lastSequence()).isZero();
    }

    @Test
    void commitRefusesRepeatedRequestId() { // I6
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);
        ledger.commit(result(1, Side.BUY, 1, "9", "r1"));

        assertThatThrownBy(() -> ledger.commit(result(1, Side.BUY, 1, "8", "r1")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.portfolio(1).orElseThrow().balance()).isEqualByComparingTo("9");
    }

    @Test
    void commitUpdatesEverythingTogether() { // I2
        InMemoryLedger ledger = new InMemoryLedger(1, SEEDS);
        TradeResult r = result(1, Side.BUY, 3, "7", "r1");

        assertThat(ledger.commit(r)).isEqualTo(1);
        assertThat(ledger.portfolio(1).orElseThrow().balance()).isEqualByComparingTo("7");
        assertThat(ledger.portfolio(1).orElseThrow().positions()).containsEntry("ACME", 3L);
        assertThat(ledger.trades(1)).containsExactly(r);
        assertThat(ledger.findByRequestId(1, "r1")).contains(r);
    }
}
