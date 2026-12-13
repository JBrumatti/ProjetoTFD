package pt.tfd.replication.urb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.Catalog;
import pt.tfd.domain.TradingDataProperties;
import pt.tfd.domain.TradingService;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeCommand;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.coordination.ReplicaProgress;
import pt.tfd.replication.ReplicationMessage;
import pt.tfd.replication.StateTransfer;
import pt.tfd.storage.InMemoryLedger;
import pt.tfd.testsupport.WritesAllowedResolver;

/**
 * FIFO-URB com três réplicas sobre uma rede simulada. A rede entrega cada mensagem quando o
 * teste manda, o que permite duplicar, reordenar e perder as mensagens de uma réplica que falha.
 */
class UrbFifoTest {

    private static final long ACCOUNT = 42;           // shard 0, 1000 €

    private record Envelope(int from, int to, ReplicationMessage message) {
    }

    private final Map<Integer, Urb> urbs = new HashMap<>();
    private final Map<Integer, Fifo> fifos = new HashMap<>();
    private final Map<Integer, InMemoryLedger> ledgers = new HashMap<>();
    private final Map<Integer, StateTransfer> transfers = new HashMap<>();
    private final Map<Integer, Set<Integer>> suspectedBy = new HashMap<>();
    private final List<Envelope> network = new ArrayList<>();
    private final Set<Integer> crashed = new HashSet<>();

    @BeforeEach
    void setUp() {
        for (int id = 1; id <= 3; id++) {
            int self = id;
            Set<Integer> peers = new HashSet<>(Set.of(1, 2, 3));
            peers.remove(self);
            suspectedBy.put(self, new HashSet<>());
            Urb urb = new Urb(self, peers, () -> Set.copyOf(suspectedBy.get(self)), (to, message) -> {
                if (!crashed.contains(self)) {
                    network.add(new Envelope(self, to, message));
                }
            });
            InMemoryLedger ledger = new InMemoryLedger(0, List.of(
                    new TradingDataProperties.AccountSeed(ACCOUNT, new BigDecimal("1000.00"))));
            urbs.put(self, urb);
            ledgers.put(self, ledger);
            Fifo fifo = new Fifo(urb, ledger);
            fifos.put(self, fifo);
            transfers.put(self, new StateTransfer(urb, fifo, ledger));
        }
    }

    // ---------------------------------------------------------------- URB

    @Test
    void entregaEmTodasAsReplicasESoDepoisDeTodasAsNaoSuspeitasReceberem() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));

        deliverFirst(e -> e.from() == 1 && e.to() == 2);          // MSG 1 → 2
        deliverFirst(e -> e.from() == 2 && e.to() == 1);          // ACK 2 → 1
        assertThat(applied).as("o primary ainda espera pela réplica 3").isNotDone();

        deliverAll();

        assertThat(applied).isCompletedWithValue(1L);
        ledgers.values().forEach(ledger -> assertThat(ledger.lastSequence()).isEqualTo(1));
    }

    @Test
    void mensagensDuplicadasSaoEntreguesUmaSoVez() {
        fifos.get(1).broadcast(trade(1));

        while (!network.isEmpty()) {
            Envelope envelope = network.remove(0);
            deliver(envelope);
            deliver(envelope);                                    // o canal pode duplicar
        }

        ledgers.values().forEach(ledger -> {
            assertThat(ledger.lastSequence()).isEqualTo(1);
            assertThat(ledger.trades(ACCOUNT)).hasSize(1);
        });
    }

    @Test
    void primaryFalhaDepoisDeUmBackupReceberEOOutroBackupTambemEntrega() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));

        deliverFirst(e -> e.from() == 1 && e.to() == 2);          // só o backup 2 recebe
        crash(1);                                                 // MSG 1 → 3 perde-se
        suspect(2, 1);
        suspect(3, 1);
        deliverAll();                                             // o backup 2 difunde a 3

        assertThat(applied).isNotDone();
        assertThat(ledgers.get(2).lastSequence()).isEqualTo(1);
        assertThat(ledgers.get(3).lastSequence()).isEqualTo(1);
    }

    @Test
    void primaryFalhaAntesDeQualquerBackupReceberENinguemEntrega() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));

        crash(1);
        suspect(2, 1);
        suspect(3, 1);
        deliverAll();

        assertThat(applied).isNotDone();
        assertThat(ledgers.get(2).lastSequence()).isZero();
        assertThat(ledgers.get(3).lastSequence()).isZero();
    }

    @Test
    void suspeitaNovaDesbloqueiaAEntregaSemChegarNenhumaMensagem() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));

        crash(3);
        deliverAll();
        assertThat(applied).as("à espera da réplica 3").isNotDone();

        suspect(1, 3);
        suspect(2, 3);

        assertThat(applied).isCompletedWithValue(1L);
        assertThat(ledgers.get(2).lastSequence()).isEqualTo(1);
    }

    // ------------------------------------------------- filtro de suspeitos (I22)

    @Test
    void liderSuspeitoQueContinuaACorrerNaoRecebeAcksNemGravaNada() {
        // A sessão do primary 1 expirou, mas ele continua a correr e julga ser líder.
        suspect(2, 1);
        suspect(3, 1);

        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));
        deliverAll();

        assertThat(applied).as("sem ACKs, o líder antigo nunca entrega").isNotDone();
        ledgers.values().forEach(ledger -> assertThat(ledger.lastSequence()).isZero());
    }

    @Test
    void mensagemDeReplicaSuspeitaNaoEConfirmadaNemDifundida() {
        suspect(2, 3);

        urbs.get(2).receive(new ReplicationMessage(ReplicationMessage.Type.MSG, 3, 1, 0, trade(1)));

        assertThat(network).as("nem ACK para 3, nem reencaminhamento para 1").isEmpty();
        assertThat(ledgers.get(2).lastSequence()).isZero();
    }

    @Test
    void ackDeReplicaSuspeitaNaoContaDepoisDeElaVoltar() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));
        deliverFirst(e -> e.from() == 1 && e.to() == 3);          // MSG 1 → 3
        suspect(1, 3);                                            // a 3 fica suspeita antes do seu ACK chegar
        deliverFirst(e -> e.from() == 3 && e.to() == 1);          // ACK 3 → 1: ignorado
        unsuspect(1, 3);                                          // a 3 reintegra-se e volta a contar

        deliverAll();                                             // a 2 recebe e confirma

        assertThat(applied).as("o ACK ignorado da 3 não ficou registado").isNotDone();
        assertThat(ledgers.get(1).lastSequence()).isZero();
    }

    // ---------------------------------------------------------------- FIFO

    @Test
    void mensagensForaDeOrdemSaoAplicadasPelaOrdemDoPrimary() {
        fifos.get(1).broadcast(trade(1));
        fifos.get(1).broadcast(trade(2));

        while (!network.isEmpty()) {
            deliver(network.remove(network.size() - 1));          // sempre a mais recente primeiro
        }

        ledgers.values().forEach(ledger -> {
            assertThat(ledger.lastSequence()).isEqualTo(2);
            assertThat(ledger.trades(ACCOUNT)).extracting(TradeResult::tradeId).containsExactly("42-1", "42-2");
            assertThat(ledger.portfolio(ACCOUNT).orElseThrow().balance()).isEqualByComparingTo("800.00");
        });
    }

    @Test
    void mensagemDeEpocaAnteriorERejeitada() {
        fifos.get(2).installEpoch(1);
        fifos.get(3).installEpoch(1);

        fifos.get(1).broadcast(trade(1));                         // primary antigo, época 0
        deliverAll();

        assertThat(ledgers.get(2).lastSequence()).isZero();
        assertThat(ledgers.get(3).lastSequence()).isZero();
    }

    @Test
    void mudarDeEpocaFalhaAsEscritasAindaNaoReplicadas() {
        CompletableFuture<Long> applied = fifos.get(1).broadcast(trade(1));
        assertThat(fifos.get(1).hasUndeliveredBroadcasts()).isTrue();

        fifos.get(1).installEpoch(1);

        assertThatThrownBy(applied::get).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(ShardUnavailableException.class);
        assertThat(fifos.get(1).hasUndeliveredBroadcasts()).isFalse();
    }

    // ---------------------------------------------------- sincronização (I13, I16)

    @Test
    void entradasDoLiderForaDeOrdemSaoAplicadasPelaOrdemEUmaSoVez() {
        Fifo fifo = fifos.get(3);

        fifo.acceptSynced(2, trade(2));                           // chega primeiro a 2
        assertThat(ledgers.get(3).lastSequence()).as("espera pela 1").isZero();

        fifo.acceptSynced(1, trade(1));
        fifo.acceptSynced(1, trade(1));                           // repetida: ignorada

        assertThat(ledgers.get(3).trades(ACCOUNT)).extracting(TradeResult::tradeId)
                .containsExactly("42-1", "42-2");
    }

    @Test
    void replicaQueVoltaPedeAoLiderOQueFaltaEFicaIgualAEle() {
        // A réplica 3 está em baixo; as outras suspeitam dela e continuam sem ela.
        crash(3);
        suspect(1, 3);
        suspect(2, 3);
        fifos.get(1).broadcast(trade(1));
        fifos.get(1).broadcast(trade(2));
        deliverAll();
        assertThat(ledgers.get(1).lastSequence()).isEqualTo(2);
        assertThat(ledgers.get(3).lastSequence()).isZero();

        // Volta. Continua suspeita, mas o pedido de sincronização passa o filtro.
        crashed.remove(3);
        transfers.get(3).catchUp(1, ReplicaProgress.fromLog(1, ledgers.get(1).logEntries()));
        deliverAll();

        assertThat(ledgers.get(3).lastSequence()).isEqualTo(2);
        assertThat(ledgers.get(3).trades(ACCOUNT)).extracting(TradeResult::tradeId)
                .containsExactly("42-1", "42-2");
    }

    @Test
    void catchUpNaoPedeNadaQuandoJaEstaEmDiaOuQuandoEOLider() {
        ReplicaProgress leader = ReplicaProgress.fromLog(1, ledgers.get(1).logEntries());

        transfers.get(1).catchUp(1, leader);                      // o próprio líder
        transfers.get(2).catchUp(1, leader);                      // em dia (os dois sem entradas)

        assertThat(network).isEmpty();
    }

    @Test
    void replicaComLogDiferenteDoLiderNaoPedeNada() {
        // O líder tem [42-1, 42-2]; a réplica 3 tem outra entrada na posição 1.
        fifos.get(1).acceptSynced(1, trade(1));
        fifos.get(1).acceptSynced(2, trade(2));
        BigDecimal price = new BigDecimal("100.00");
        TradeResult other = new TradeResult("42-1", "OUTRO", ACCOUNT, Side.BUY, "ACME", 1, price, price,
                new BigDecimal("900.00"));                // a mesma compra, mas de outro pedido
        fifos.get(3).acceptSynced(1, other);
        ReplicaProgress leader = ReplicaProgress.fromLog(1, ledgers.get(1).logEntries());

        transfers.get(3).catchUp(1, leader);

        // Os hashes da entrada 1 não coincidem: não copia nada por cima de um log diferente (I16).
        assertThat(network).isEmpty();
        assertThat(ledgers.get(3).lastSequence()).isEqualTo(1);
    }

    // ---------------------------------------------------- integração com o TradingService

    @Test
    void timeoutDevolve503ENaoReutilizaASequenciaNemDuplicaOPedido() {
        TradingService primary = new TradingService(0,
                new Catalog(Map.of("ACME", new BigDecimal("100.00"))),
                ledgers.get(1), fifos.get(1), Duration.ofMillis(50), WritesAllowedResolver.withoutRouting());
        TradeCommand command = new TradeCommand(ACCOUNT, Side.BUY, "ACME", 1, "R1");

        assertThatThrownBy(() -> primary.execute(command)).isInstanceOf(ShardUnavailableException.class);
        // A repetição não cria uma segunda operação enquanto a primeira não for aplicada (I6).
        assertThatThrownBy(() -> primary.execute(command)).isInstanceOf(ShardUnavailableException.class);
        assertThat(network).allMatch(e -> e.message().sequenceNumber() == 1);

        deliverAll();

        TradeResult result = primary.execute(command);           // devolve o resultado guardado
        assertThat(result.tradeId()).isEqualTo("42-1");
        ledgers.values().forEach(ledger -> assertThat(ledger.trades(ACCOUNT)).hasSize(1));
    }

    // ---------------------------------------------------------------- rede simulada

    private static TradeResult trade(int n) {
        BigDecimal price = new BigDecimal("100.00");
        return new TradeResult(ACCOUNT + "-" + n, "R" + n, ACCOUNT, Side.BUY, "ACME", 1, price, price,
                new BigDecimal("1000.00").subtract(price.multiply(BigDecimal.valueOf(n))));
    }

    private void deliver(Envelope envelope) {
        if (!crashed.contains(envelope.to())) {
            urbs.get(envelope.to()).receive(envelope.message());
        }
    }

    private void deliverAll() {
        while (!network.isEmpty()) {
            deliver(network.remove(0));
        }
    }

    private void deliverFirst(Predicate<Envelope> which) {
        Envelope envelope = network.stream().filter(which).findFirst().orElseThrow();
        network.remove(envelope);
        deliver(envelope);
    }

    /** A réplica para; o que ainda não tinha saído dela perde-se. */
    private void crash(int id) {
        crashed.add(id);
        network.removeIf(e -> e.from() == id);
    }

    private void suspect(int by, int who) {
        suspectedBy.get(by).add(who);
        urbs.get(by).onSuspectedChange();
    }

    private void unsuspect(int by, int who) {
        suspectedBy.get(by).remove(who);
        urbs.get(by).onSuspectedChange();
    }
}
