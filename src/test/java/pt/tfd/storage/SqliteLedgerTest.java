package pt.tfd.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.Catalog;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.domain.TradingDataProperties;
import pt.tfd.domain.TradingService;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;

class SqliteLedgerTest {

    private static final long ACCOUNT = 42;
    private static final String REQUEST_ID = "C42-001";

    @TempDir
    Path tempDir;

    @Test
    void reopeningLedgerKeepsTradePortfolioSequenceAndIdempotency() {
        TradingDataProperties data = data();
        TradeCommand command = new TradeCommand(ACCOUNT, Side.BUY, "ACME", 5, REQUEST_ID);
        TradingService originalService = service(new SqliteLedger(replica(), data));

        TradeResult first = originalService.execute(command);

        SqliteLedger reopenedLedger = new SqliteLedger(replica(), data);
        TradingService reopenedService = service(reopenedLedger);

        assertThat(reopenedService.execute(command)).isEqualTo(first); // I6 after reopen
        assertThat(reopenedLedger.portfolio(ACCOUNT)).get()
                .satisfies(portfolio -> {
                    assertThat(portfolio.balance()).isEqualByComparingTo("500.00");
                    assertThat(portfolio.positions()).containsEntry("ACME", 5L);
                });
        assertThat(reopenedLedger.trades(ACCOUNT)).containsExactly(first);
        assertThat(reopenedLedger.findByRequestId(ACCOUNT, REQUEST_ID)).contains(first);
        assertThat(reopenedLedger.lastSequence()).isEqualTo(1);
        assertThat(reopenedLedger.logEntries()).containsExactly(new SequencedTrade(1, first));
    }

    @Test
    void failedWriteRollsBackTradeAndAccountChangesTogether() throws Exception {
        TradingDataProperties data = data();
        SqliteLedger ledger = new SqliteLedger(replica(), data);
        try (var connection = DriverManager.getConnection(jdbcUrl());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER reject_balance_update
                    BEFORE UPDATE OF balance ON accounts
                    BEGIN
                        SELECT RAISE(ABORT, 'forced failure for atomicity test');
                    END
                    """);
        }

        TradeResult result = new TradeResult("42-1", REQUEST_ID, ACCOUNT, Side.BUY,
                "ACME", 5, new BigDecimal("100.00"), new BigDecimal("500.00"), new BigDecimal("500.00"));

        assertThatThrownBy(() -> ledger.commit(result)).isInstanceOf(IllegalStateException.class);

        assertThat(ledger.portfolio(ACCOUNT)).get()
                .satisfies(portfolio -> {
                    assertThat(portfolio.balance()).isEqualByComparingTo("1000.00");
                    assertThat(portfolio.positions()).isEmpty();
                });
        assertThat(ledger.trades(ACCOUNT)).isEmpty();
        assertThat(ledger.findByRequestId(ACCOUNT, REQUEST_ID)).isEmpty();
        assertThat(ledger.lastSequence()).isZero();
    }

    private TradingService service(Ledger ledger) {
        Fifo fifo = new Fifo(new Urb(1, Set.of(), Set::of, (to, message) -> { }), ledger);
        return new TradingService(0, new Catalog(Map.of("ACME", new BigDecimal("100.00"))), ledger, fifo,
                Duration.ofSeconds(1));
    }

    private ReplicaProperties replica() {
        return new ReplicaProperties(1, 0, 9000, tempDir.toString(), List.of(),
                "http://localhost:8080", "localhost:2181");
    }

    private TradingDataProperties data() {
        return new TradingDataProperties(
                List.of(new TradingDataProperties.AccountSeed(ACCOUNT, new BigDecimal("1000.00"))),
                Map.of("ACME", new BigDecimal("100.00")));
    }

    private String jdbcUrl() {
        return "jdbc:sqlite:" + tempDir.resolve("ledger.sqlite");
    }
}
