package pt.tfd.storage;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.ShardMath;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.domain.TradingDataProperties;

/**
 * Implementação volátil de apoio aos testes unitários, não usada pela aplicação.
 *
 * <p>Não cumpre I1: o estado perde-se quando o processo termina. A aplicação usa
 * {@link SqliteLedger} para guardar o estado no volume local da réplica.
 */
public class InMemoryLedger implements Ledger {

    private static final Logger log = LoggerFactory.getLogger(InMemoryLedger.class);

    private final Map<Long, AccountState> accounts = new HashMap<>();
    private final List<SequencedTrade> logEntries = new ArrayList<>();
    private long lastSequence;

    /** Cria o estado com as contas de {@code seeds} cujo shard é {@code shardId}. */
    public InMemoryLedger(int shardId, List<TradingDataProperties.AccountSeed> seeds) {
        for (TradingDataProperties.AccountSeed seed : seeds) {
            if (ShardMath.shardOf(seed.id()) == shardId) {
                if (accounts.putIfAbsent(seed.id(), new AccountState(seed.balance())) != null) {
                    throw new IllegalArgumentException("Conta pré-carregada repetida: " + seed.id());
                }
            }
        }
        log.warn("Armazenamento em memória (provisório, não persistente): {} contas do shard {}",
                accounts.size(), shardId);
    }

    @Override
    public synchronized Optional<Portfolio> portfolio(long userId) {
        AccountState account = accounts.get(userId);
        if (account == null) {
            return Optional.empty();
        }
        return Optional.of(new Portfolio(userId, account.balance, account.positions));
    }

    @Override
    public synchronized List<TradeResult> trades(long userId) {
        AccountState account = accounts.get(userId);
        return account == null ? List.of() : List.copyOf(account.trades);
    }

    @Override
    public synchronized Optional<TradeResult> findByRequestId(long userId, String requestId) {
        AccountState account = accounts.get(userId);
        return account == null ? Optional.empty() : Optional.ofNullable(account.byRequestId.get(requestId));
    }

    @Override
    public synchronized int tradeCount(long userId) {
        AccountState account = accounts.get(userId);
        return account == null ? 0 : account.trades.size();
    }

    @Override
    public synchronized long commit(TradeResult result) {
        AccountState account = accounts.get(result.userId());
        if (account == null) {
            throw new IllegalStateException("Conta inexistente: " + result.userId());
        }
        if (account.byRequestId.containsKey(result.requestId())) {
            throw new IllegalStateException("requestId já registado: " + result.requestId());
        }
        long current = account.positions.getOrDefault(result.symbol(), 0L);
        long newQuantity = result.side() == Side.BUY
                ? Math.addExact(current, result.quantity())
                : current - result.quantity();
        BigDecimal expectedTotal = result.price().multiply(BigDecimal.valueOf(result.quantity()));
        BigDecimal expectedBalance = result.side() == Side.BUY
                ? account.balance.subtract(result.total())
                : account.balance.add(result.total());
        if (expectedTotal.compareTo(result.total()) != 0 || expectedBalance.compareTo(result.balance()) != 0) {
            throw new IllegalStateException("Operação incoerente com o estado da conta (saldo "
                    + account.balance.toPlainString() + "): " + result);
        }
        if (newQuantity < 0 || result.balance().signum() < 0) {
            throw new IllegalStateException("Saldo ou posição negativos (I5): " + result);
        }

        // Todas as verificações estão feitas: a partir daqui nada falha (I2).
        account.balance = result.balance();
        if (newQuantity == 0) {
            account.positions.remove(result.symbol());
        } else {
            account.positions.put(result.symbol(), newQuantity);
        }
        account.trades.add(result);
        account.byRequestId.put(result.requestId(), result);
        long sequence = ++lastSequence;
        logEntries.add(new SequencedTrade(sequence, result));
        return sequence;
    }

    @Override
    public synchronized long lastSequence() {
        return lastSequence;
    }

    @Override
    public synchronized List<SequencedTrade> logEntries() {
        return List.copyOf(logEntries);
    }

    private static final class AccountState {
        private BigDecimal balance;
        private final Map<String, Long> positions = new TreeMap<>();
        private final List<TradeResult> trades = new ArrayList<>();
        private final Map<String, TradeResult> byRequestId = new HashMap<>();

        private AccountState(BigDecimal balance) {
            this.balance = balance;
        }
    }
}
