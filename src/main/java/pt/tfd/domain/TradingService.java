package pt.tfd.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.AccountNotFoundException;
import pt.tfd.domain.exception.InsufficientFundsException;
import pt.tfd.domain.exception.InsufficientSharesException;
import pt.tfd.domain.exception.InvalidQuantityException;
import pt.tfd.domain.exception.RequestIdConflictException;
import pt.tfd.domain.exception.UnknownSymbolException;
import pt.tfd.domain.exception.WrongShardException;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.routing.PrimaryResolver;
import pt.tfd.storage.Ledger;

/**
 * Lógica da aplicação: valida e executa compras e vendas sobre as contas deste shard.
 *
 * <p>Invariantes:
 * <ul>
 *   <li><b>I3 / I8</b>: as escritas são executadas uma de cada vez (um único lock por shard).
 *       A validação do saldo e a aplicação acontecem dentro do mesmo lock, por isso de duas
 *       compras simultâneas que excedam o saldo só uma passa;</li>
 *   <li><b>I5</b>: compras sem saldo e vendas sem ações são recusadas antes de alterar o estado;</li>
 *   <li><b>I6</b>: um {@code requestId} repetido com os mesmos parâmetros devolve o resultado
 *       guardado, sem novo efeito;</li>
 *   <li><b>I7</b>: um {@code requestId} repetido com parâmetros diferentes é recusado.</li>
 * </ul>
 * As recusas não ficam registadas: um pedido recusado pode ser repetido com o mesmo
 * {@code requestId}.
 *
 * <p>Uma escrita só é aplicada se {@link PrimaryResolver#assertLocalLeadership()} a autorizar
 * (I11, I14). Antes disso só se verifica o shard e a existência da conta, que são fixos e não
 * dependem da liderança.
 */
@Service
public class TradingService {

    private final int shardId;
    private final Catalog catalog;
    private final Ledger ledger;
    private final PrimaryResolver leadership;
    private final ReentrantLock writeLock = new ReentrantLock(true);

    @Autowired
    public TradingService(ReplicaProperties replica, Catalog catalog, Ledger ledger, PrimaryResolver leadership) {
        this(replica.shardId(), catalog, ledger, leadership);
    }

    public TradingService(int shardId, Catalog catalog, Ledger ledger, PrimaryResolver leadership) {
        this.shardId = shardId;
        this.catalog = catalog;
        this.ledger = ledger;
        this.leadership = leadership;
    }

    public TradeResult execute(TradeCommand command) {
        checkShard(command.userId());
        // As contas são fixas e iguais em todas as réplicas: uma conta inexistente é 404 seja qual
        // for o estado da liderança (I20). Não lê nada que dependa da replicação.
        if (ledger.portfolio(command.userId()).isEmpty()) {
            throw new AccountNotFoundException(command.userId());
        }
        leadership.assertLocalLeadership();
        writeLock.lock();
        try {
            Portfolio portfolio = ledger.portfolio(command.userId())
                    .orElseThrow(() -> new AccountNotFoundException(command.userId()));

            var previous = ledger.findByRequestId(command.userId(), command.requestId());
            if (previous.isPresent()) {
                if (previous.get().sameParametersAs(command)) {
                    leadership.assertLocalLeadership();
                    return previous.get();
                }
                throw new RequestIdConflictException(command.userId(), command.requestId());
            }

            BigDecimal price = catalog.priceOf(command.symbol())
                    .orElseThrow(() -> new UnknownSymbolException(command.symbol()));
            if (command.quantity() <= 0) {
                throw new InvalidQuantityException(command.quantity());
            }

            BigDecimal total = price.multiply(BigDecimal.valueOf(command.quantity()));
            BigDecimal newBalance = switch (command.side()) {
                case BUY -> {
                    if (total.compareTo(portfolio.balance()) > 0) {
                        throw new InsufficientFundsException(command.userId(), total, portfolio.balance());
                    }
                    yield portfolio.balance().subtract(total);
                }
                case SELL -> {
                    long held = portfolio.quantityOf(command.symbol());
                    if (command.quantity() > held) {
                        throw new InsufficientSharesException(
                                command.userId(), command.symbol(), command.quantity(), held);
                    }
                    yield portfolio.balance().add(total);
                }
            };

            String tradeId = command.userId() + "-" + (ledger.tradeCount(command.userId()) + 1);
            TradeResult result = new TradeResult(tradeId, command.requestId(), command.userId(),
                    command.side(), command.symbol(), command.quantity(), price, total, newBalance);
            ledger.commit(result);
            leadership.assertLocalLeadership();
            return result;
        } finally {
            writeLock.unlock();
        }
    }

    public Portfolio portfolio(long userId) {
        checkShard(userId);
        return ledger.portfolio(userId).orElseThrow(() -> new AccountNotFoundException(userId));
    }

    public List<TradeResult> trades(long userId) {
        checkShard(userId);
        if (ledger.portfolio(userId).isEmpty()) {
            throw new AccountNotFoundException(userId);
        }
        return ledger.trades(userId);
    }

    private void checkShard(long userId) {
        if (ShardMath.shardOf(userId) != shardId) {
            throw new WrongShardException(userId, shardId);
        }
    }
}
