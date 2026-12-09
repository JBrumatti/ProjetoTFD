package pt.tfd.storage;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.ShardMath;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.domain.TradingDataProperties;

/**
 * Ledger durável e local a uma réplica, guardado num ficheiro SQLite em {@code DATA_DIR}.
 * Usa WAL e confirmações síncronas; a operação, a carteira, o histórico e o resultado por
 * {@code requestId} são gravados na mesma transação local (I1, I2, I3 e I6).
 */
@Component
public class SqliteLedger implements Ledger {

    private static final Logger log = LoggerFactory.getLogger(SqliteLedger.class);
    private static final String DATABASE_FILENAME = "ledger.sqlite";

    private final String jdbcUrl;

    public SqliteLedger(ReplicaProperties replica, TradingDataProperties data) {
        Path dataDirectory = Path.of(replica.dataDir()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException e) {
            throw new IllegalStateException("Não foi possível criar o diretório de dados da réplica: "
                    + dataDirectory, e);
        }

        Path databaseFile = dataDirectory.resolve(DATABASE_FILENAME);
        this.jdbcUrl = "jdbc:sqlite:" + databaseFile;
        initialize(replica.shardId(), data.accounts());
        log.info("Ledger SQLite inicializado para o shard {} em {}", replica.shardId(), databaseFile);
    }

    @Override
    public synchronized Optional<Portfolio> portfolio(long userId) {
        try (Connection connection = openConnection()) {
            Optional<BigDecimal> balance = findBalance(connection, userId);
            if (balance.isEmpty()) {
                return Optional.empty();
            }

            SortedMap<String, Long> positions = new TreeMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT symbol, quantity FROM positions WHERE user_id = ? ORDER BY symbol")) {
                statement.setLong(1, userId);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        positions.put(rows.getString("symbol"), rows.getLong("quantity"));
                    }
                }
            }
            return Optional.of(new Portfolio(userId, balance.orElseThrow(), positions));
        } catch (SQLException e) {
            throw storageFailure("consultar carteira", e);
        }
    }

    @Override
    public synchronized List<TradeResult> trades(long userId) {
        List<TradeResult> results = new ArrayList<>();
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT trade_id, request_id, user_id, side, symbol, quantity, price, total, balance "
                             + "FROM trades WHERE user_id = ? ORDER BY sequence")) {
            statement.setLong(1, userId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    results.add(readTrade(rows));
                }
            }
            return List.copyOf(results);
        } catch (SQLException e) {
            throw storageFailure("consultar histórico", e);
        }
    }

    @Override
    public synchronized Optional<TradeResult> findByRequestId(long userId, String requestId) {
        try (Connection connection = openConnection()) {
            return findByRequestId(connection, userId, requestId);
        } catch (SQLException e) {
            throw storageFailure("consultar requestId", e);
        }
    }

    @Override
    public synchronized int tradeCount(long userId) {
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM trades WHERE user_id = ?")) {
            statement.setLong(1, userId);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return Math.toIntExact(rows.getLong(1));
            }
        } catch (SQLException | ArithmeticException e) {
            throw storageFailure("contar operações", e);
        }
    }

    @Override
    public synchronized long commit(TradeResult result) {
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                long sequence = apply(connection, result);
                connection.commit();
                return sequence;
            } catch (SQLException e) {
                rollback(connection, e);
                throw storageFailure("persistir operação", e);
            } catch (RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        } catch (SQLException e) {
            throw storageFailure("persistir operação", e);
        }
    }

    @Override
    public synchronized long lastSequence() {
        try (Connection connection = openConnection()) {
            return lastSequence(connection);
        } catch (SQLException e) {
            throw storageFailure("consultar sequência", e);
        }
    }

    @Override
    public synchronized List<SequencedTrade> logEntries() {
        List<SequencedTrade> entries = new ArrayList<>();
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT sequence, trade_id, request_id, user_id, side, symbol, quantity, price, total, balance "
                             + "FROM trades ORDER BY sequence");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                entries.add(new SequencedTrade(rows.getLong("sequence"), readTrade(rows)));
            }
            return List.copyOf(entries);
        } catch (SQLException e) {
            throw storageFailure("ler log persistido", e);
        }
    }

    private void initialize(int shardId, List<TradingDataProperties.AccountSeed> seeds) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl)) {
            setJournalMode(connection);
            configureDurability(connection);
            try (Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS accounts (
                            user_id INTEGER PRIMARY KEY,
                            balance TEXT NOT NULL
                        )
                        """);
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS positions (
                            user_id INTEGER NOT NULL,
                            symbol TEXT NOT NULL,
                            quantity INTEGER NOT NULL CHECK (quantity > 0),
                            PRIMARY KEY (user_id, symbol),
                            FOREIGN KEY (user_id) REFERENCES accounts(user_id)
                        )
                        """);
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS trades (
                            sequence INTEGER NOT NULL UNIQUE,
                            trade_id TEXT NOT NULL UNIQUE,
                            request_id TEXT NOT NULL,
                            user_id INTEGER NOT NULL,
                            side TEXT NOT NULL,
                            symbol TEXT NOT NULL,
                            quantity INTEGER NOT NULL CHECK (quantity > 0),
                            price TEXT NOT NULL,
                            total TEXT NOT NULL,
                            balance TEXT NOT NULL,
                            PRIMARY KEY (user_id, request_id),
                            FOREIGN KEY (user_id) REFERENCES accounts(user_id)
                        )
                        """);
            }

            connection.setAutoCommit(false);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO accounts(user_id, balance) VALUES (?, ?) "
                            + "ON CONFLICT(user_id) DO NOTHING")) {
                for (TradingDataProperties.AccountSeed seed : seeds) {
                    if (ShardMath.shardOf(seed.id()) == shardId) {
                        insert.setLong(1, seed.id());
                        insert.setString(2, seed.balance().toPlainString());
                        insert.addBatch();
                    }
                }
                insert.executeBatch();
            }
            connection.commit();
        } catch (SQLException e) {
            throw storageFailure("inicializar base de dados local", e);
        }
    }

    private static void setJournalMode(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA journal_mode=WAL")) {
            if (!result.next() || !"wal".equalsIgnoreCase(result.getString(1))) {
                throw new SQLException("O SQLite não ativou o modo WAL");
            }
        }
    }

    private Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try {
            configureDurability(connection);
            return connection;
        } catch (SQLException e) {
            try {
                connection.close();
            } catch (SQLException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    private static void configureDurability(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA synchronous=FULL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
        }
    }

    private static long apply(Connection connection, TradeResult result) throws SQLException {
        BigDecimal currentBalance = findBalance(connection, result.userId())
                .orElseThrow(() -> new IllegalStateException("Conta inexistente: " + result.userId()));
        if (result.quantity() <= 0) {
            throw new IllegalStateException("Quantidade inválida: " + result.quantity());
        }
        if (findByRequestId(connection, result.userId(), result.requestId()).isPresent()) {
            throw new IllegalStateException("requestId já registado: " + result.requestId());
        }

        long currentQuantity = findPosition(connection, result.userId(), result.symbol());
        long newQuantity = result.side() == Side.BUY
                ? Math.addExact(currentQuantity, result.quantity())
                : Math.subtractExact(currentQuantity, result.quantity());
        BigDecimal expectedTotal = result.price().multiply(BigDecimal.valueOf(result.quantity()));
        BigDecimal expectedBalance = result.side() == Side.BUY
                ? currentBalance.subtract(result.total())
                : currentBalance.add(result.total());
        if (expectedTotal.compareTo(result.total()) != 0
                || expectedBalance.compareTo(result.balance()) != 0) {
            throw new IllegalStateException("Operação incoerente com o estado da conta: " + result);
        }
        if (newQuantity < 0 || result.balance().signum() < 0) {
            throw new IllegalStateException("Saldo ou posição negativos (I5): " + result);
        }

        long sequence = Math.addExact(lastSequence(connection), 1);
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO trades(sequence, trade_id, request_id, user_id, side, symbol,
                                   quantity, price, total, balance)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setLong(1, sequence);
            insert.setString(2, result.tradeId());
            insert.setString(3, result.requestId());
            insert.setLong(4, result.userId());
            insert.setString(5, result.side().name());
            insert.setString(6, result.symbol());
            insert.setLong(7, result.quantity());
            insert.setString(8, result.price().toPlainString());
            insert.setString(9, result.total().toPlainString());
            insert.setString(10, result.balance().toPlainString());
            insert.executeUpdate();
        }

        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE accounts SET balance = ? WHERE user_id = ?")) {
            update.setString(1, result.balance().toPlainString());
            update.setLong(2, result.userId());
            if (update.executeUpdate() != 1) {
                throw new IllegalStateException("A conta desapareceu durante a transação: " + result.userId());
            }
        }

        if (newQuantity == 0) {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM positions WHERE user_id = ? AND symbol = ?")) {
                delete.setLong(1, result.userId());
                delete.setString(2, result.symbol());
                delete.executeUpdate();
            }
        } else {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO positions(user_id, symbol, quantity) VALUES (?, ?, ?)
                    ON CONFLICT(user_id, symbol) DO UPDATE SET quantity = excluded.quantity
                    """)) {
                upsert.setLong(1, result.userId());
                upsert.setString(2, result.symbol());
                upsert.setLong(3, newQuantity);
                upsert.executeUpdate();
            }
        }
        return sequence;
    }

    private static Optional<BigDecimal> findBalance(Connection connection, long userId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT balance FROM accounts WHERE user_id = ?")) {
            statement.setLong(1, userId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new BigDecimal(rows.getString("balance"))) : Optional.empty();
            }
        }
    }

    private static long findPosition(Connection connection, long userId, String symbol) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT quantity FROM positions WHERE user_id = ? AND symbol = ?")) {
            statement.setLong(1, userId);
            statement.setString(2, symbol);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong("quantity") : 0;
            }
        }
    }

    private static Optional<TradeResult> findByRequestId(Connection connection, long userId, String requestId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT trade_id, request_id, user_id, side, symbol, quantity, price, total, balance
                FROM trades WHERE user_id = ? AND request_id = ?
                """)) {
            statement.setLong(1, userId);
            statement.setString(2, requestId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(readTrade(rows)) : Optional.empty();
            }
        }
    }

    private static TradeResult readTrade(ResultSet row) throws SQLException {
        return new TradeResult(
                row.getString("trade_id"),
                row.getString("request_id"),
                row.getLong("user_id"),
                Side.valueOf(row.getString("side")),
                row.getString("symbol"),
                row.getLong("quantity"),
                new BigDecimal(row.getString("price")),
                new BigDecimal(row.getString("total")),
                new BigDecimal(row.getString("balance")));
    }

    private static long lastSequence(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("SELECT COALESCE(MAX(sequence), 0) FROM trades")) {
            row.next();
            return row.getLong(1);
        }
    }

    private static void rollback(Connection connection, Exception original) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            original.addSuppressed(rollbackError);
        }
    }

    private IllegalStateException storageFailure(String action, Exception cause) {
        return new IllegalStateException("Falha ao " + action + " no ledger SQLite local", cause);
    }
}
