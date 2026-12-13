package pt.tfd.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.AccountNotFoundException;
import pt.tfd.domain.exception.InsufficientFundsException;
import pt.tfd.domain.exception.InsufficientSharesException;
import pt.tfd.domain.exception.InvalidQuantityException;
import pt.tfd.domain.exception.RequestIdConflictException;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.exception.UnknownSymbolException;
import pt.tfd.domain.exception.WrongShardException;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.routing.PrimaryResolver;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.storage.Ledger;

// Valida e executa compras e vendas sobre as contas deste shard.
//
// - I3, I8: as escritas são executadas uma de cada vez, com um único lock por shard. A validação do
//   saldo e a aplicação acontecem dentro do mesmo lock, por isso de duas compras simultâneas que
//   excedam o saldo só uma passa.
// - I5: compras sem saldo e vendas sem ações são recusadas antes de alterar o estado.
// - I6: um requestId repetido com os mesmos parâmetros devolve o resultado guardado, sem novo efeito.
// - I7: um requestId repetido com parâmetros diferentes é recusado.
// - As recusas não ficam registadas: um pedido recusado pode ser repetido com o mesmo requestId.
//
// A escrita é difundida pelo FIFO-URB e só é devolvida depois de entregue e persistida nesta
// réplica. Se não for replicada a tempo, o pedido recebe 503 e o cliente repete-o com o mesmo
// requestId.
@Service
public class TradingService {

    // Um timeout não prova que a replicação falhou: só que ainda não terminou.
    private static final Duration REPLICATION_TIMEOUT = Duration.ofSeconds(10);

    private final int shardId;
    private final Catalog catalog;
    private final Ledger ledger;
    private final PrimaryResolver leadership;
    // Justo (fair): as escritas à espera entram pela ordem de chegada.
    private final ReentrantLock writeLock = new ReentrantLock(true);
    private final Fifo fifoReplication;
    private final Duration replicationTimeout;

    /**
     * Cria o serviço para esta réplica (usado pelo Spring).
     *
     * @param replica identificação desta réplica
     * @param catalog preços das ações
     * @param ledger estado local das contas
     * @param fifoReplication difunde as escritas no shard
     * @param leadership confirma se esta réplica pode escrever
     */
    @Autowired
    public TradingService(ReplicaProperties replica, Catalog catalog, Ledger ledger, Fifo fifoReplication, PrimaryResolver leadership) {
        this(replica.shardId(), catalog, ledger, fifoReplication, REPLICATION_TIMEOUT, leadership);
    }

    /**
     * Cria o serviço (usado nos testes, com outro timeout).
     *
     * @param shardId shard desta réplica
     * @param catalog preços das ações
     * @param ledger estado local das contas
     * @param fifoReplication difunde as escritas no shard
     * @param replicationTimeout tempo máximo à espera da replicação
     * @param leadership confirma se esta réplica pode escrever
     */
    public TradingService(int shardId, Catalog catalog, Ledger ledger, Fifo fifoReplication,
                          Duration replicationTimeout, PrimaryResolver leadership) {
        this.shardId = shardId;
        this.catalog = catalog;
        this.ledger = ledger;
        this.fifoReplication = fifoReplication;
        this.replicationTimeout = replicationTimeout;
        this.leadership = leadership;
    }

    /**
     * Valida e executa uma compra ou venda, e só a devolve depois de replicada. Lança uma
     * TradingException se o pedido é recusado.
     *
     * @param command pedido do cliente
     */
    public TradeResult execute(TradeCommand command) {
        checkShard(command.userId());
        // As contas são fixas e iguais em todas as réplicas: uma conta inexistente dá 404 seja qual
        // for o estado da liderança (I20).
        if (ledger.portfolio(command.userId()).isEmpty()) {
            throw new AccountNotFoundException(command.userId());
        }
        // Recusa logo, sem esperar pelo lock, se esta réplica não pode escrever (I11, I14).
        leadership.assertLocalLeadership();
        writeLock.lock();
        try {
            // Uma escrita anterior deu timeout e ainda não foi aplicada aqui. Validar esta agora
            // usaria um saldo que ainda não a inclui (I5, I8).
            if (fifoReplication.hasUndeliveredBroadcasts()) {
                throw new ShardUnavailableException("uma escrita anterior ainda não foi replicada");
            }
            Portfolio portfolio = ledger.portfolio(command.userId())
                    .orElseThrow(() -> new AccountNotFoundException(command.userId()));

            var previous = ledger.findByRequestId(command.userId(), command.requestId());
            // Repetição do mesmo pedido: devolve o resultado guardado, sem novo efeito (I6), mas só se
            // ainda for líder. Com outros parâmetros é um conflito (I7).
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

            // n-ésima operação da conta, para o tradeId <userId>-<n>.
            String tradeId = command.userId() + "-" + (ledger.tradeCount(command.userId()) + 1);
            TradeResult result = new TradeResult(tradeId, command.requestId(), command.userId(),
                    command.side(), command.symbol(), command.quantity(), price, total, newBalance);
            // O Ledger não é alterado aqui: o FIFO faz o commit quando a entrada é entregue.
            awaitReplication(fifoReplication.broadcast(result));
            // Entregue e persistida não é o mesmo que confirmada. Se a liderança se perdeu entretanto,
            // não confirma (I11): o cliente repete com o mesmo requestId.
            leadership.assertLocalLeadership();
            return result;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Devolve a carteira da conta, lida do estado local.
     *
     * @param userId conta
     */
    public Portfolio portfolio(long userId) {
        checkShard(userId);
        return ledger.portfolio(userId).orElseThrow(() -> new AccountNotFoundException(userId));
    }

    /**
     * Devolve as operações confirmadas da conta, pela ordem em que foram aplicadas.
     *
     * @param userId conta
     */
    public List<TradeResult> trades(long userId) {
        checkShard(userId);
        if (ledger.portfolio(userId).isEmpty()) {
            throw new AccountNotFoundException(userId);
        }
        return ledger.trades(userId);
    }

    /**
     * Espera que o FIFO entregue e persista a escrita. Lança ShardUnavailableException se demorar
     * demais ou se a época mudar entretanto.
     *
     * @param applied future devolvida pelo broadcast
     */
    private void awaitReplication(CompletableFuture<Long> applied) {
        try {
            applied.get(replicationTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ShardUnavailableException("a operação ainda não foi replicada; repita com o mesmo requestId");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ShardUnavailableException("interrompido à espera da replicação");
        } catch (ExecutionException e) {
            // Ex.: ShardUnavailableException do FIFO quando a época muda antes da entrega.
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("Falha ao aplicar a operação replicada", e.getCause());
        }
    }

    /**
     * Lança WrongShardException se a conta não é deste shard.
     *
     * @param userId conta
     */
    private void checkShard(long userId) {
        if (ShardMath.shardOf(userId) != shardId) {
            throw new WrongShardException(userId, shardId);
        }
    }
}
