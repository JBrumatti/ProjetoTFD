package pt.tfd.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.exception.AccountNotFoundException;
import pt.tfd.domain.exception.InsufficientFundsException;
import pt.tfd.domain.exception.InsufficientSharesException;
import pt.tfd.domain.exception.InvalidQuantityException;
import pt.tfd.domain.exception.RequestIdConflictException;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.exception.UnknownSymbolException;
import pt.tfd.domain.exception.WrongShardException;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.storage.InMemoryLedger;
import pt.tfd.routing.PrimaryResolver;
import pt.tfd.testsupport.SingleReplicaService;
import pt.tfd.testsupport.WritesAllowedResolver;

class TradingServiceTest {

    private static final long ACCOUNT = 42;   // shard 0, 1000 €
    private static final long OTHER = 2;      // shard 0, 0 €

    private InMemoryLedger ledger;
    private TradingService service;

    @BeforeEach
    void setUp() {
        ledger = new InMemoryLedger(0, List.of(
                new TradingDataProperties.AccountSeed(ACCOUNT, new BigDecimal("1000.00")),
                new TradingDataProperties.AccountSeed(OTHER, new BigDecimal("0.00")),
                new TradingDataProperties.AccountSeed(43, new BigDecimal("1000.00"))));
        Catalog catalog = new Catalog(Map.of("ACME", new BigDecimal("100.00"), "GLOBEX", new BigDecimal("42.50")));
        service = SingleReplicaService.create(catalog, ledger, WritesAllowedResolver.withoutRouting());
    }

    private static TradeCommand buy(String symbol, long qty, String requestId) {
        return new TradeCommand(ACCOUNT, Side.BUY, symbol, qty, requestId);
    }

    private static TradeCommand sell(String symbol, long qty, String requestId) {
        return new TradeCommand(ACCOUNT, Side.SELL, symbol, qty, requestId);
    }

    @Test
    void buyDebitsBalanceAndAddsShares() {
        TradeResult r = service.execute(buy("ACME", 5, "C42-001"));

        assertThat(r.tradeId()).isEqualTo("42-1");
        assertThat(r.price()).isEqualByComparingTo("100.00");
        assertThat(r.total()).isEqualByComparingTo("500.00");
        assertThat(r.balance()).isEqualByComparingTo("500.00");
        Portfolio p = service.portfolio(ACCOUNT);
        assertThat(p.balance()).isEqualByComparingTo("500.00");
        assertThat(p.positions()).containsEntry("ACME", 5L);
        assertThat(service.trades(ACCOUNT)).containsExactly(r);
    }

    @Test
    void sellRemovesSharesAndCreditsBalance() {
        service.execute(buy("ACME", 5, "r1"));
        TradeResult r = service.execute(sell("acme", 5, "r2"));

        assertThat(r.symbol()).isEqualTo("ACME");
        assertThat(r.balance()).isEqualByComparingTo("1000.00");
        assertThat(service.portfolio(ACCOUNT).positions()).isEmpty();
        assertThat(service.trades(ACCOUNT)).extracting(TradeResult::tradeId).containsExactly("42-1", "42-2");
    }

    @Test
    void buyWithoutFundsIsRejectedAndLeavesStateUnchanged() { // I5
        assertThatThrownBy(() -> service.execute(buy("ACME", 11, "r1")))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(service.portfolio(ACCOUNT).balance()).isEqualByComparingTo("1000.00");
        assertThat(service.trades(ACCOUNT)).isEmpty();
        assertThat(ledger.lastSequence()).isZero();
    }

    @Test
    void buyOfExactBalanceIsAccepted() {
        assertThat(service.execute(buy("ACME", 10, "r1")).balance()).isEqualByComparingTo("0");
    }

    @Test
    void sellWithoutSharesIsRejected() { // I5
        service.execute(buy("ACME", 2, "r1"));

        assertThatThrownBy(() -> service.execute(sell("ACME", 3, "r2")))
                .isInstanceOf(InsufficientSharesException.class);
        assertThat(service.portfolio(ACCOUNT).positions()).containsEntry("ACME", 2L);
    }

    @Test
    void rejectedRequestIsNotRegisteredAndCanBeRetried() {
        assertThatThrownBy(() -> service.execute(sell("ACME", 1, "r1")))
                .isInstanceOf(InsufficientSharesException.class);
        service.execute(buy("ACME", 1, "r0"));

        assertThat(service.execute(sell("ACME", 1, "r1")).balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    void unknownSymbolAndInvalidQuantityAreRejected() {
        assertThatThrownBy(() -> service.execute(buy("NOPE", 1, "r1")))
                .isInstanceOf(UnknownSymbolException.class);
        assertThatThrownBy(() -> service.execute(buy("ACME", 0, "r2")))
                .isInstanceOf(InvalidQuantityException.class);
        assertThatThrownBy(() -> service.execute(buy("ACME", -1, "r3")))
                .isInstanceOf(InvalidQuantityException.class);
    }

    @Test
    void unknownAccountIsRejected() {
        assertThatThrownBy(() -> service.execute(new TradeCommand(4, Side.BUY, "ACME", 1, "r1")))
                .isInstanceOf(AccountNotFoundException.class);
        assertThatThrownBy(() -> service.portfolio(4)).isInstanceOf(AccountNotFoundException.class);
        assertThatThrownBy(() -> service.trades(4)).isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void accountOfOtherShardIsRejected() {
        assertThatThrownBy(() -> service.portfolio(43)).isInstanceOf(WrongShardException.class);
        assertThatThrownBy(() -> service.execute(new TradeCommand(43, Side.BUY, "ACME", 1, "r1")))
                .isInstanceOf(WrongShardException.class);
    }

    @Test
    void leadershipLossPreventsWriteBeforeItTouchesTheLedger() {
        PrimaryResolver expiredLeadership = new PrimaryResolver() {
            @Override
            public pt.tfd.routing.PrimaryLocation primaryOf(int shardId) {
                throw new UnsupportedOperationException("Não usado");
            }

            @Override
            public void assertLocalLeadership() {
                throw new ShardUnavailableException("sessão ZooKeeper perdida");
            }
        };
        TradingService suspended = SingleReplicaService.create(
                new Catalog(Map.of("ACME", new BigDecimal("100.00"))), ledger, expiredLeadership);

        assertThatThrownBy(() -> suspended.execute(buy("ACME", 1, "leadership-lost")))
                .isInstanceOf(ShardUnavailableException.class);
        assertThat(ledger.lastSequence()).isZero();
        assertThat(ledger.trades(ACCOUNT)).isEmpty();
    }

    @Test
    void unknownAccountIsReportedEvenWithoutLeadership() { // I20
        PrimaryResolver refusesWrites = new PrimaryResolver() {
            @Override
            public pt.tfd.routing.PrimaryLocation primaryOf(int shardId) {
                throw new UnsupportedOperationException("Não usado");
            }

            @Override
            public void assertLocalLeadership() {
                throw new ShardUnavailableException("sem duas réplicas sincronizadas");
            }
        };
        TradingService suspended = SingleReplicaService.create(
                new Catalog(Map.of("ACME", new BigDecimal("100.00"))), ledger, refusesWrites);

        assertThatThrownBy(() -> suspended.execute(new TradeCommand(4242, Side.BUY, "ACME", 1, "r1")))
                .isInstanceOf(AccountNotFoundException.class);
        assertThat(ledger.lastSequence()).isZero();
    }

    @Test
    void repeatedRequestIdReturnsStoredResultWithoutSecondDebit() { // I6
        TradeResult first = service.execute(buy("ACME", 5, "C42-001"));
        TradeResult again = service.execute(buy("acme", 5, "C42-001"));

        assertThat(again).isEqualTo(first);
        assertThat(service.portfolio(ACCOUNT).balance()).isEqualByComparingTo("500.00");
        assertThat(service.trades(ACCOUNT)).hasSize(1);
        assertThat(ledger.lastSequence()).isEqualTo(1);
    }

    @Test
    void repeatedRequestIdWithDifferentParametersIsConflict() { // I7
        service.execute(buy("ACME", 5, "C42-001"));

        assertThatThrownBy(() -> service.execute(buy("ACME", 4, "C42-001")))
                .isInstanceOf(RequestIdConflictException.class);
        assertThatThrownBy(() -> service.execute(buy("GLOBEX", 5, "C42-001")))
                .isInstanceOf(RequestIdConflictException.class);
        assertThatThrownBy(() -> service.execute(sell("ACME", 5, "C42-001")))
                .isInstanceOf(RequestIdConflictException.class);
        assertThat(service.portfolio(ACCOUNT).balance()).isEqualByComparingTo("500.00");
        assertThat(service.trades(ACCOUNT)).hasSize(1);
    }

    @Test
    void sameRequestIdInDifferentAccountsIsIndependent() {
        service.execute(buy("ACME", 1, "same"));
        assertThatThrownBy(() -> service.execute(new TradeCommand(OTHER, Side.BUY, "ACME", 1, "same")))
                .isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void writesGetConsecutiveSequenceNumbers() { // I3
        service.execute(buy("ACME", 1, "r1"));
        assertThat(ledger.lastSequence()).isEqualTo(1);
        service.execute(buy("GLOBEX", 1, "r2"));
        assertThat(ledger.lastSequence()).isEqualTo(2);
        service.execute(sell("ACME", 1, "r3"));
        assertThat(ledger.lastSequence()).isEqualTo(3);
        assertThat(service.trades(ACCOUNT)).extracting(TradeResult::requestId).containsExactly("r1", "r2", "r3");
    }

    @Test
    void concurrentBuysExceedingBalanceConfirmOnlyOne() throws Exception { // I8
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> outcomes = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String requestId = "concurrent-" + i;
                outcomes.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.execute(buy("ACME", 6, requestId)); // 600 € cada, saldo 1000 €
                        return true;
                    } catch (InsufficientFundsException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            long confirmed = 0;
            for (Future<Boolean> f : outcomes) {
                if (f.get()) {
                    confirmed++;
                }
            }
            assertThat(confirmed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(service.portfolio(ACCOUNT).balance()).isEqualByComparingTo("400.00");
        assertThat(service.portfolio(ACCOUNT).positions()).containsEntry("ACME", 6L);
    }

    @Test
    void concurrentRetriesOfSameRequestIdHaveOneEffect() throws Exception { // I6
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TradeResult>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return service.execute(buy("ACME", 1, "retry"));
                }));
            }
            start.countDown();
            TradeResult first = results.get(0).get();
            for (Future<TradeResult> f : results) {
                assertThat(f.get()).isEqualTo(first);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(service.portfolio(ACCOUNT).balance()).isEqualByComparingTo("900.00");
        assertThat(ledger.lastSequence()).isEqualTo(1);
    }
}
