package pt.tfd.storage;

import java.util.List;
import java.util.Optional;
import pt.tfd.domain.model.Portfolio;
import pt.tfd.domain.model.TradeResult;

// Estado das contas do shard: saldos, posições, histórico e resultados por requestId. É a fronteira
// com o armazenamento local da réplica. As implementações têm de garantir:
//
// - I2: commit atualiza saldo, posição, histórico e resultado do requestId numa única transação
//   local (tudo ou nada).
// - I1: quando commit termina, a operação está gravada em disco de forma síncrona.
// - I3: cada commit recebe o número de sequência seguinte do shard.
//
// O commit é chamado pelo FIFO, uma entrada de cada vez e pela ordem do log. As leituras vêm do
// TradingService, da eleição e da transferência de estado.
public interface Ledger {

    /**
     * Devolve a carteira atual da conta, ou vazio se a conta não existe neste shard.
     *
     * @param userId conta
     */
    Optional<Portfolio> portfolio(long userId);

    /**
     * Devolve as operações confirmadas da conta, pela ordem em que foram aplicadas.
     *
     * @param userId conta
     */
    List<TradeResult> trades(long userId);

    /**
     * Devolve o resultado guardado para o requestId na conta, se existir.
     *
     * @param userId conta
     * @param requestId identificador do pedido
     */
    Optional<TradeResult> findByRequestId(long userId, String requestId);

    /**
     * Devolve o número de operações já aplicadas à conta.
     *
     * @param userId conta
     */
    int tradeCount(long userId);

    /**
     * Aplica a operação e guarda o resultado pelo requestId, tudo de uma vez (I2), e devolve a
     * sequência atribuída (I3). Lança IllegalStateException se a operação deixasse saldo ou posição
     * negativos (I5), se o requestId já existe (I6), se foi calculada sobre outro saldo (sinal de
     * divergência, I4) ou se a gravação falha. Quem aplica o log tem de parar nesse caso, nunca
     * saltar a entrada.
     *
     * @param result operação a aplicar
     */
    long commit(TradeResult result);

    /** Devolve o número de sequência da última operação aplicada no shard (0 se nenhuma). */
    long lastSequence();

    /**
     * Devolve o log completo por ordem de sequência, para a eleição e a transferência de estado
     * compararem o progresso das réplicas.
     */
    List<SequencedTrade> logEntries();
}
