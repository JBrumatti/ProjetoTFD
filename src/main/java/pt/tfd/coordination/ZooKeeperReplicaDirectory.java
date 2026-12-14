package pt.tfd.coordination;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.WatchedEvent;
import org.apache.zookeeper.Watcher;
import org.apache.zookeeper.ZooDefs;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.data.Stat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import pt.tfd.ReplicaProperties;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.replication.StateTransfer;
import pt.tfd.replication.ZooKeeperFailureDetector;
import pt.tfd.storage.Ledger;
import pt.tfd.routing.PrimaryLocation;
import pt.tfd.routing.RoutingProperties;
import pt.tfd.routing.StaticPrimaryResolver;

// Coordenação de uma réplica com o ZooKeeper: regista a réplica, publica o primary inicial, faz as
// eleições e acompanha a reintegração.
//
// Um ciclo corre a cada 250 ms em todas as réplicas e, por esta ordem: publica o resumo do log,
// lê a época, atualiza o detetor de falhas, tenta uma eleição se não há primary, pede as entradas
// em falta ao primary, regista a réplica como viva quando está em dia e, no primary, marca o
// leader-ready quando os backups estão em dia.
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public final class ZooKeeperReplicaDirectory implements ReplicaDirectory, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ZooKeeperReplicaDirectory.class);
    private static final String ROOT = "/tfd";

    private final ReplicaProperties replica;
    private final CoordinationProperties coordination;
    private final StaticPrimaryResolver bootstrapPrimaries;
    private final Ledger ledger;
    private final ZooKeeperFailureDetector failureDetector;
    private volatile ZooKeeper client;
    private final EpochNotifier epochs = new EpochNotifier();
    private final StateTransfer stateTransfer;

    private final AtomicBoolean running = new AtomicBoolean();
    // Impede iniciar mais do que uma tarefa de reconexão para a mesma réplica.
    private final AtomicBoolean reconnecting = new AtomicBoolean();
    // A sessão está ligada. Partilhado com o ciclo de coordenação.
    private volatile boolean connected;
    // Enquanto for true, esta réplica não se regista como viva: está atrasada ou acabou de voltar (I16).
    private volatile boolean waitingToRejoin = true;
    private volatile Thread electionThread;
    // Última entrada do resumo publicado; -1 obriga a publicar de novo.
    private volatile long publishedCandidateSequence = -1;

    /**
     * Cria o diretório. Só liga ao ZooKeeper em start.
     *
     * @param replica identificação desta réplica
     * @param coordination opções do ZooKeeper
     * @param routing primary inicial de cada shard
     * @param ledger log local
     * @param failureDetector detetor a atualizar com as réplicas vivas
     * @param stateTransfer pede as entradas em falta ao primary
     */
    public ZooKeeperReplicaDirectory(
            ReplicaProperties replica,
            CoordinationProperties coordination,
            RoutingProperties routing,
            Ledger ledger, ZooKeeperFailureDetector failureDetector, StateTransfer stateTransfer) {
        this.replica = replica;
        this.coordination = coordination;
        this.bootstrapPrimaries = new StaticPrimaryResolver(routing);
        this.ledger = ledger;
        this.failureDetector = failureDetector;
        this.stateTransfer = stateTransfer;
    }

    /**
     * Regista quem quer saber das mudanças de época (o URB e o FIFO). Tem de ser chamado antes de
     * start, para não perder a época lida no arranque.
     *
     * @param listener recebe cada época nova
     */
    public void onEpochChange(LongConsumer listener) {
        epochs.addListener(listener);
    }

    /**
     * Liga ao ZooKeeper, publica o primary inicial se for o caso, lê a época e arranca o ciclo de
     * coordenação. A réplica só se regista como viva quando estiver em dia.
     */
    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            // Primeiro liga e regista os dados; depois tenta o bootstrap e inicia a eleição.
            connectAndRegister();
            bootstrapInitialLeader();
            refreshEpoch();                    // num reinício, a época já existe e não é a 1
            startElectionMonitor();
            log.info("Réplica {} do shard {} ligada ao ZooKeeper em {} (regista-se quando estiver em dia)",
                    replica.replicaId(), replica.shardId(), replica.httpUrl());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            stop();
            throw new IllegalStateException("Interrompido ao ligar ao ZooKeeper", exception);
        } catch (Exception exception) {
            stop();
            throw new IllegalStateException("Não foi possível iniciar a coordenação ZooKeeper", exception);
        }
    }

    /**
     * Abre a sessão, espera pela ligação, cria os nós persistentes que faltam e publica o resumo do
     * log. Não regista a réplica como viva: isso fica para rejoinIfCaughtUp (I16).
     */
    private void connectAndRegister() throws Exception {
        CountDownLatch connectedLatch = new CountDownLatch(1);
        ZooKeeper newClient = new ZooKeeper(replica.zookeeper(),
                Math.toIntExact(coordination.sessionTimeout().toMillis()), event -> {
                    onEvent(event);
                    if (event.getState() == Watcher.Event.KeeperState.SyncConnected) {
                        connectedLatch.countDown();
                    }
                });
        client = newClient;
        if (!connectedLatch.await(coordination.connectionTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("Timeout ao ligar ao ensemble ZooKeeper");
        }
        connected = true;
        ensurePersistentPath(ROOT);
        ensurePersistentPath("/tfd/replicas");
        ensurePersistentPath("/tfd/replicas/" + replica.shardId());
        ensurePersistentPath("/tfd/shards");
        ensurePersistentPath("/tfd/shards/" + replica.shardId());
        ensurePersistentPath(ZooKeeperPaths.candidates(replica.shardId()));
        registerLocalCandidate();
        // O nó "estou vivo" só é criado pelo rejoinIfCaughtUp, quando o log estiver em dia (I16).
    }

    /**
     * Segue o estado da sessão. Se expirou, os nós efémeros desapareceram: a réplica tem de se
     * reintegrar e abre uma sessão nova.
     *
     * @param event evento do ZooKeeper
     */
    private void onEvent(WatchedEvent event) {
        if (event.getType() == Watcher.Event.EventType.None) {
            connected = event.getState() == Watcher.Event.KeeperState.SyncConnected;
            if (event.getState() == Watcher.Event.KeeperState.Expired) {
                publishedCandidateSequence = -1;
                waitingToRejoin = true;           // os outros já não contam com ela: tem de se reintegrar
                log.error("Sessão ZooKeeper expirada para a réplica {} do shard {}; coordenação suspensa",
                        replica.replicaId(), replica.shardId());
                reconnectAfterExpiration();
            }
        }
    }

    /**
     * Abre uma sessão nova numa thread à parte, a tentar de segundo a segundo. A sessão nova não
     * recupera a liderança: só uma eleição a pode dar. Só corre uma tentativa de cada vez.
     */
    private void reconnectAfterExpiration() {
        if (!running.get() || !reconnecting.compareAndSet(false, true)) {
            return;
        }
        // A nova sessão volta a registar a réplica; não recupera automaticamente a liderança.
        Thread.ofVirtual().name("tfd-zookeeper-reconnect-" + replica.shardId() + "-" + replica.replicaId())
                .start(() -> {
                    try {
                        while (running.get() && !connected) {
                            ZooKeeper expired = client;
                            client = null;
                            if (expired != null) {
                                try {
                                    expired.close();
                                } catch (InterruptedException exception) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                            }
                            try {
                                connectAndRegister();
                                log.info("Sessão ZooKeeper renovada para a réplica {} do shard {}; liderança não retomada",
                                        replica.replicaId(), replica.shardId());
                            } catch (InterruptedException exception) {
                                Thread.currentThread().interrupt();
                                return;
                            } catch (Exception exception) {
                                log.warn("Falha ao renovar sessão ZooKeeper da réplica {} do shard {}: {}",
                                        replica.replicaId(), replica.shardId(), exception.getMessage());
                                try {
                                    Thread.sleep(1000);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                            }
                        }
                    } finally {
                        reconnecting.set(false);
                    }
                });
    }

    /**
     * Cria um nó persistente, se ainda não existir (outra réplica pode ter chegado primeiro).
     *
     * @param path caminho do nó
     */
    private void ensurePersistentPath(String path) throws KeeperException, InterruptedException {
        try {
            client.create(path, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
        } catch (KeeperException.NodeExistsException ignored) {
            // O caminho partilhado já foi criado por outra réplica.
        }
    }

    /**
     * Cria o nó efémero "estou vivo" com o endereço HTTP. Lança IllegalStateException se outra
     * sessão já tem esse nó.
     */
    private void registerLocalReplica() throws KeeperException, InterruptedException {
        String path = ZooKeeperPaths.replica(replica.shardId(), replica.replicaId());
        byte[] address = replica.httpUrl().getBytes(StandardCharsets.UTF_8);
        try {
            client.create(path, address, ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.EPHEMERAL);
        } catch (KeeperException.NodeExistsException exception) {
            Stat existing = new Stat();
            client.getData(path, false, existing);
            if (existing.getEphemeralOwner() != client.getSessionId()) {
                throw new IllegalStateException("Já existe uma sessão ativa para a réplica " + replica.replicaId()
                        + " do shard " + replica.shardId(), exception);
            }
            client.setData(path, address, existing.getVersion());
        }
    }

    /**
     * Publica o resumo do log desta réplica, só se mudou desde a última vez. Se o log não se
     * consegue resumir, retira o resumo antigo.
     */
    private synchronized void registerLocalCandidate() throws KeeperException, InterruptedException {
        String path = ZooKeeperPaths.candidate(replica.shardId(), replica.replicaId());
        Stat current = client.exists(path, false);
        if (current != null && current.getEphemeralOwner() == client.getSessionId()
                && publishedCandidateSequence == ledger.lastSequence()) {
            return;
        }
        byte[] progress;
        ReplicaProgress snapshot;
        try {
            snapshot = ReplicaProgress.fromLog(replica.replicaId(), ledger.logEntries());
            progress = snapshot.encode();
        } catch (IllegalStateException exception) {
            removeLocalCandidate(path);
            throw exception;
        }
        try {
            client.create(path, progress, ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.EPHEMERAL);
        } catch (KeeperException.NodeExistsException exception) {
            Stat existing = new Stat();
            client.getData(path, false, existing);
            if (existing.getEphemeralOwner() != client.getSessionId()) {
                throw new IllegalStateException("Já existe um candidato ativo para a réplica " + replica.replicaId(),
                        exception);
            }
            client.setData(path, progress, existing.getVersion());
        }
        publishedCandidateSequence = snapshot.lastSequence();
    }

    /**
     * Apaga o resumo do log, só se foi criado por esta sessão.
     *
     * @param path caminho do nó
     */
    private void removeLocalCandidate(String path) throws KeeperException, InterruptedException {
        Stat stat = client.exists(path, false);
        if (stat != null && stat.getEphemeralOwner() == client.getSessionId()) {
            client.delete(path, stat.getVersion());
        }
    }

    /**
     * Na réplica configurada como primary inicial, publica a época 1 e a liderança numa única
     * transação. Só acontece uma vez por shard: depois disso, o primary só muda por eleição.
     */
    private void bootstrapInitialLeader() throws KeeperException, InterruptedException {
        int initialReplica = bootstrapPrimaries.primaryOf(replica.shardId()).replicaId();
        if (initialReplica != replica.replicaId()) {
            return;
        }
        List<org.apache.zookeeper.Op> transaction = List.of(
                org.apache.zookeeper.Op.create(ZooKeeperPaths.initialized(replica.shardId()),
                        new byte[] {1}, ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT),
                org.apache.zookeeper.Op.create(ZooKeeperPaths.epoch(replica.shardId()),
                        "1".getBytes(StandardCharsets.UTF_8), ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT),
                org.apache.zookeeper.Op.create(ZooKeeperPaths.lastLeader(replica.shardId()),
                        Integer.toString(replica.replicaId()).getBytes(StandardCharsets.UTF_8),
                        ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT),
                org.apache.zookeeper.Op.create(ZooKeeperPaths.readiness(replica.shardId()),
                        new LeadershipReadiness(1, true).encode(), ZooDefs.Ids.OPEN_ACL_UNSAFE,
                        CreateMode.PERSISTENT),
                org.apache.zookeeper.Op.create(ZooKeeperPaths.leader(replica.shardId()),
                        new LeadershipRecord(replica.replicaId(), 1).encode(),
                        ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.EPHEMERAL));
        try {
            client.multi(transaction);
            epochs.publish(1);                 // só depois do multi: antes disso a época não é nossa
            log.info("Primary inicial do shard {} publicado na época 1 (réplica {})",
                    replica.shardId(), replica.replicaId());
        } catch (KeeperException.NodeExistsException ignored) {
            // O bootstrap já ocorreu. Uma eleição futura será responsável por publicar nova época.
        }
    }

    /** Arranca o ciclo de coordenação numa thread virtual. */
    private void startElectionMonitor() {
        electionThread = Thread.ofVirtual()
                .name("tfd-zookeeper-election-" + replica.shardId() + "-" + replica.replicaId())
                .start(this::electionLoop);
    }

    /**
     * Ciclo de coordenação, a cada 250 ms. Um passo que falha é tentado outra vez na ronda
     * seguinte.
     */
    private void electionLoop() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            if (connected) {
                try {
                    registerLocalCandidate();
                    refreshEpoch();
                    refreshAliveReplicas();
                    tryElectIfLeaderAbsent();
                    publishLeaderProgress();
                    rejoinIfCaughtUp();
                    markReadyIfBackupsCaughtUp();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } catch (Exception exception) {
                    log.debug("Eleição do shard {} ainda não pode avançar: {}",
                            replica.shardId(), exception.getMessage());
                }
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Lê a época do shard e passa-a ao URB e ao FIFO. É assim que os backups sabem de uma eleição e
     * passam a rejeitar o primary antigo (I10).
     */
    private void refreshEpoch() throws KeeperException, InterruptedException {
        byte[] data;
        try {
            data = client.getData(ZooKeeperPaths.epoch(replica.shardId()), false, null);
        } catch (KeeperException.NoNodeException notYet) {
            return;                            // o primary inicial ainda não fez o bootstrap
        }
        epochs.publish(Long.parseLong(new String(data, StandardCharsets.UTF_8)));
    }

    /**
     * Se não há primary, compara os resumos dos dois backups e, se esta réplica ganhar, publica-se
     * como primary com a época seguinte (I9, I12). Época, último primary, leader-ready e liderança
     * mudam numa única transação; se outra réplica mudou algum deles entretanto, a transação falha
     * e não há dois primaries.
     */
    private void tryElectIfLeaderAbsent() throws KeeperException, InterruptedException {
        int shardId = replica.shardId();
        if (client.exists(ZooKeeperPaths.leader(shardId), false) != null) {
            return;
        }
        System.out.println("Morreu o líder");

        Stat lastLeaderStat = new Stat();
        int previousLeaderId = Integer.parseInt(new String(
                client.getData(ZooKeeperPaths.lastLeader(shardId), false, lastLeaderStat), StandardCharsets.UTF_8));
        List<ReplicaProgress> backups = new ArrayList<>();
        for (String child : client.getChildren(ZooKeeperPaths.candidates(shardId), false)) {
            int candidateId = Integer.parseInt(child);
            if (candidateId != previousLeaderId) {
                byte[] progress = client.getData(ZooKeeperPaths.candidate(shardId, candidateId), false, null);
                ReplicaProgress candidate = ReplicaProgress.decode(progress);
                if (candidate.replicaId() != candidateId) {
                    throw new IllegalStateException("Identidade do candidato não corresponde ao nó ZooKeeper");
                }
                backups.add(candidate);
            }
        }
        // A política compara os logs persistidos dos dois backups e escolhe o elegível.
        var decision = LogElectionPolicy.choose(backups, previousLeaderId);
        if (decision.isEmpty() || decision.orElseThrow().leaderReplicaId() != replica.replicaId()) {
            return;
        }
        ElectionDecision election = decision.orElseThrow();

        Stat epochStat = new Stat();
        long currentEpoch = Long.parseLong(new String(
                client.getData(ZooKeeperPaths.epoch(shardId), false, epochStat), StandardCharsets.UTF_8));
        long nextEpoch = Math.addExact(currentEpoch, 1);
        Stat readinessStat = new Stat();
        client.getData(ZooKeeperPaths.readiness(shardId), false, readinessStat);
        // Atualiza época, último líder, prontidão e líder numa única operação atómica.
        List<org.apache.zookeeper.Op> transaction = List.of(
                org.apache.zookeeper.Op.setData(ZooKeeperPaths.epoch(shardId),
                        Long.toString(nextEpoch).getBytes(StandardCharsets.UTF_8), epochStat.getVersion()),
                org.apache.zookeeper.Op.setData(ZooKeeperPaths.lastLeader(shardId),
                        Integer.toString(replica.replicaId()).getBytes(StandardCharsets.UTF_8),
                        lastLeaderStat.getVersion()),
                org.apache.zookeeper.Op.setData(ZooKeeperPaths.readiness(shardId),
                        new LeadershipReadiness(nextEpoch, election.backupsAlreadyMatch()).encode(),
                        readinessStat.getVersion()),
                org.apache.zookeeper.Op.create(ZooKeeperPaths.leader(shardId),
                        new LeadershipRecord(replica.replicaId(), nextEpoch).encode(),
                        ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.EPHEMERAL));
        try {
            client.multi(transaction);
            epochs.publish(nextEpoch);         // instalada antes de a liderança ficar pronta a servir
            log.info("Réplica {} eleita primary do shard {} na época {} com sequência {} (backups já iguais: {})",
                    replica.replicaId(), shardId, nextEpoch, election.leaderSequence(),
                    election.backupsAlreadyMatch());
        } catch (KeeperException.NodeExistsException | KeeperException.BadVersionException ignored) {
            // Outra eleição venceu ou a época mudou; a próxima ronda volta a observar o ZooKeeper.
        }
    }

    /**
     * Lê o endereço HTTP de uma réplica viva. Lança ShardUnavailableException se não está registada
     * ou se não há ligação ao ZooKeeper.
     *
     * @param shardId shard
     * @param replicaId réplica
     */
    @Override
    public PrimaryLocation location(int shardId, int replicaId) {
        ensureConnected();
        try {
            String path = ZooKeeperPaths.replica(shardId, replicaId);
            byte[] data = client.getData(path, false, null);
            URI address = URI.create(new String(data, StandardCharsets.UTF_8));
            return new PrimaryLocation(shardId, replicaId, address);
        } catch (KeeperException | InterruptedException | IllegalArgumentException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ShardUnavailableException("endereço da réplica " + replicaId + " do shard "
                    + shardId + " indisponível no ZooKeeper");
        }
    }

    /**
     * Lê o primary atual e a época. Lança ShardUnavailableException se não há primary ou ligação.
     *
     * @param shardId shard
     */
    @Override
    public LeadershipRecord leader(int shardId) {
        ensureConnected();
        try {
            return LeadershipRecord.decode(client.getData(ZooKeeperPaths.leader(shardId), false, null));
        } catch (KeeperException | InterruptedException | IllegalArgumentException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ShardUnavailableException("primary do shard " + shardId + " indisponível no ZooKeeper");
        }
    }

    /**
     * Diz se o leader-ready está a true para esta época. Na dúvida, diz que não.
     *
     * @param shardId shard
     * @param epoch época do primary
     */
    @Override
    public boolean leadershipReady(int shardId, long epoch) {
        ensureConnected();
        try {
            LeadershipReadiness readiness = LeadershipReadiness.decode(
                    client.getData(ZooKeeperPaths.readiness(shardId), false, null));
            return readiness.epoch() == epoch && readiness.ready();
        } catch (KeeperException | InterruptedException | IllegalArgumentException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    /**
     * Diz se há pelo menos um backup registado como vivo (I1, questão 1). Um backup só se regista
     * em dia (I16), por isso recebe todas as entradas pelo URB e grava-as mesmo que o primary falhe
     * a seguir. Sem nenhum, a escrita perdia-se no failover (I12). Na dúvida, diz que não.
     *
     * @param shardId shard
     */
    @Override
    public boolean hasSynchronizedWriteQuorum(int shardId) {
        ensureConnected();
        try {
            int backups = 0;
            for (String child : client.getChildren(ZooKeeperPaths.shardChildren(shardId), false)) {
                if (Integer.parseInt(child) != replica.replicaId()) {
                    backups++;
                }
            }
            return backups >= 1;
        } catch (KeeperException | InterruptedException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;                                 // na dúvida, recusa a escrita (503)
        }
    }

    /** Passa ao detetor de falhas as réplicas registadas como vivas. */
    private void refreshAliveReplicas() throws InterruptedException, KeeperException {
        Set<Integer> aliveIds = new HashSet<>();
        for (String child : client.getChildren(ZooKeeperPaths.shardChildren(replica.shardId()), false)) {
            aliveIds.add(Integer.parseInt(child));
        }
        failureDetector.update(aliveIds);
    }

    /**
     * Lê o primary e o resumo do seu log e passa-os ao StateTransfer, que pede as entradas em falta
     * se esta réplica estiver atrasada (I13, I16).
     */
    private void publishLeaderProgress() throws KeeperException, InterruptedException {
        LeadershipRecord leader = readLeaderOrNull();
        if (leader == null) {
            return;                                   // não há líder agora: tenta na ronda seguinte
        }
        stateTransfer.catchUp(leader.replicaId(), readProgress(leader.replicaId()));
    }

    /**
     * Reintegração (I16): no arranque e depois de a sessão expirar, só cria o nó "estou vivo"
     * quando o log local é igual ao do primary (mesma última entrada e mesmos hashes). Até lá as
     * outras réplicas continuam a suspeitar dela e só a transferência de estado passa. Sem primary,
     * espera.
     */
    private void rejoinIfCaughtUp() throws KeeperException, InterruptedException {
        if (!waitingToRejoin) {
            return;
        }
        LeadershipRecord leader = readLeaderOrNull();
        if (leader == null) {
            return;                                   // sem líder: espera pela eleição
        }
        if (leader.replicaId() != replica.replicaId()) {
            ReplicaProgress leaderProgress = readProgress(leader.replicaId());
            ReplicaProgress mine = ReplicaProgress.fromLog(replica.replicaId(), ledger.logEntries());
            if (mine.lastSequence() < leaderProgress.lastSequence()) {
                return;                               // ainda atrasada: o catchUp continua a pedir
            }
            if (!mine.isPrefixOf(leaderProgress)) {
                return;                               // log diferente do líder (hashes): não volta
            }
        }
        // Sou o líder, ou já estou em dia com ele.
        registerLocalReplica();
        waitingToRejoin = false;
        log.info("Réplica {} do shard {} reintegrada com o log até à entrada {}",
                replica.replicaId(), replica.shardId(), ledger.lastSequence());
    }

    /** Devolve o primary atual, ou null se não houver nenhum. */
    private LeadershipRecord readLeaderOrNull() throws KeeperException, InterruptedException {
        try {
            return LeadershipRecord.decode(
                    client.getData(ZooKeeperPaths.leader(replica.shardId()), false, null));
        } catch (KeeperException.NoNodeException noLeader) {
            return null;
        }
    }

    /**
     * Lê o resumo do log que uma réplica publicou.
     *
     * @param replicaId réplica
     */
    private ReplicaProgress readProgress(int replicaId) throws KeeperException, InterruptedException {
        return ReplicaProgress.decode(
                client.getData(ZooKeeperPaths.candidate(replica.shardId(), replicaId), false, null));
    }

    /**
     * Só no primary: põe o leader-ready a true quando todos os backups vivos têm o log até à mesma
     * entrada (I13). Sem nenhum backup vivo fica a false, e o shard não aceita escritas (I14).
     */
    private void markReadyIfBackupsCaughtUp() throws KeeperException, InterruptedException {
        int shardId = replica.shardId();
        LeadershipRecord leader = readLeaderOrNull();
        if (leader == null || leader.replicaId() != replica.replicaId()) {
            return;                                   // só o líder decide se está pronto
        }

        Stat readinessStat = new Stat();
        LeadershipReadiness readiness = LeadershipReadiness.decode(
                client.getData(ZooKeeperPaths.readiness(shardId), false, readinessStat));
        if (readiness.ready() || readiness.epoch() != leader.epoch()) {
            return;                                   // já está pronto
        }

        long mine = ledger.lastSequence();
        int backupsInDay = 0;
        for (String child : client.getChildren(ZooKeeperPaths.shardChildren(shardId), false)) {
            int backupId = Integer.parseInt(child);
            if (backupId == replica.replicaId()) {
                continue;
            }
            ReplicaProgress backup;
            try {
                backup = readProgress(backupId);
            } catch (KeeperException.NoNodeException notPublished) {
                return;                                   // ainda não publicou o progresso
            }
            if (backup.lastSequence() != mine) {
                return;                                   // este backup ainda está atrasado
            }
            backupsInDay++;
        }
        if (backupsInDay == 0) {
            return;                                       // nenhum backup vivo
        }
        client.setData(ZooKeeperPaths.readiness(shardId),
                new LeadershipReadiness(leader.epoch(), true).encode(), readinessStat.getVersion());
        log.info("Primary {} do shard {} pronto na época {}: os backups têm o log até à entrada {}",
                replica.replicaId(), shardId, leader.epoch(), mine);
    }

    /**
     * Lança ShardUnavailableException se não há ligação ao ZooKeeper: sem ela não se pode confiar
     * numa leitura da liderança.
     */
    private void ensureConnected() {
        if (!connected || client == null || !client.getState().isConnected()) {
            throw new ShardUnavailableException("ligação ao ZooKeeper indisponível");
        }
    }

    /** Para o ciclo e fecha a sessão. Os nós efémeros desta réplica desaparecem. */
    @Override
    public synchronized void stop() {
        running.set(false);
        connected = false;
        Thread monitor = electionThread;
        if (monitor != null) {
            monitor.interrupt();
        }
        ZooKeeper current = client;
        client = null;
        if (current != null) {
            try {
                current.close();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Diz se a coordenação está a correr. */
    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Arranca sozinho com a aplicação. */
    @Override
    public boolean isAutoStartup() {
        return true;
    }

    /** Fase mais baixa: arranca antes dos outros componentes com ciclo de vida, como o URB. */
    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }
}
