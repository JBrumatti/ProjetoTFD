package pt.tfd.storage;

import java.util.List;
import java.util.Optional;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.model.TradeResult;

/**
 * Estado das contas do shard: saldos, posições, histórico e resultados por {@code requestId}.
 *
 * <p>É a fronteira com o armazenamento local da réplica. As implementações devem garantir:
 * <ul>
 *   <li><b>I2</b>: {@link #commit(TradeResult)} atualiza saldo, posição, histórico e resultado
 *       do {@code requestId} numa única transação local (tudo ou nada);</li>
 *   <li><b>I1</b>: quando {@code commit} termina, a operação está gravada de forma síncrona em
 *       disco (quando houver uma implementação persistente);</li>
 *   <li><b>I3</b>: cada {@code commit} recebe o número de sequência seguinte do shard.</li>
 * </ul>
 * As chamadas são feitas em série pelo {@link pt.tfd.domain.TradingService}.
 */
public interface Ledger {

    /** Carteira atual da conta, ou vazio se a conta não existir neste shard. */
    Optional<Portfolio> portfolio(long userId);

    /** Operações confirmadas da conta, pela ordem em que foram aplicadas. */
    List<TradeResult> trades(long userId);

    /** Resultado guardado para o {@code requestId} na conta, se existir. */
    Optional<TradeResult> findByRequestId(long userId, String requestId);

    /** Número de operações já aplicadas à conta. */
    int tradeCount(long userId);

    /**
     * Aplica a operação ao estado da conta e guarda o resultado pelo seu {@code requestId},
     * atomicamente (I2). Devolve o número de sequência atribuído (I3).
     *
     * <p>O saldo em {@code result} tem de ser o saldo atual mais ou menos {@code total}: uma
     * operação calculada sobre um estado diferente é recusada em vez de aplicada. Numa réplica,
     * esta exceção indica divergência (I4) e tem de parar a aplicação do log: nunca pode ser
     * ignorada nem fazer saltar a entrada.
     *
     * @throws IllegalStateException se a operação deixasse saldo ou posição negativos (I5), se o
     *                               {@code requestId} já estiver registado (I6) ou se a operação
     *                               for incoerente com o estado da conta
     */
    long commit(TradeResult result);

    /** Número de sequência da última operação aplicada no shard (0 se nenhuma). */
    long lastSequence();

    /** Log completo em ordem de sequência, para comparar prefixos durante uma eleição. */
    List<SequencedTrade> logEntries();
}
