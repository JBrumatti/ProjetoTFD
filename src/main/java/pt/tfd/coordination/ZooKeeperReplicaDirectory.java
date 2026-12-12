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

/** Regista a réplica, publica o primary inicial e acompanha eleições no ZooKeeper. */
@Component
@ConditionalOnProperty(prefix = "tfd.coordination", name = "enabled", havingValue = "true")
public final class ZooKeeperReplicaDirectory implements ReplicaDirectory, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ZooKeeperReplicaDirectory.class);
    private static final String ROOT = "/tfd"; // Raiz de todos os dados de coordenação deste projeto.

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
    // Estado da ligação e recursos partilhados com o monitor de eleição.
    private volatile boolean connected;
    /** I16: enquanto for true, esta réplica não se regista como viva (está atrasada ou acabou de voltar). */
    private volatile boolean waitingToRejoin = true;
    private volatile Thread electionThread;
    private volatile long publishedCandidateSequence = -1;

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
     * Regista quem quer saber das mudanças de época (por exemplo, o FIFO). Tem de ser chamado
     * antes de {@link #start()} para não perder a época lida no arranque.
     */
    public void onEpochChange(LongConsumer listener) {
        epochs.addListener(listener);
    }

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

    private void connectAndRegister() throws Exception {
        // Espera pela sessão ativa antes de criar ou atualizar qualquer nó.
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

    private void onEvent(WatchedEvent event) {
        // As sessões expiradas perdem os nós efémeros e têm de ser recriadas.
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

    private void ensurePersistentPath(String path) throws KeeperException, InterruptedException {
        // Cria a estrutura duradoura; é normal outra réplica ter chegado primeiro.
        try {
            client.create(path, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
        } catch (KeeperException.NodeExistsException ignored) {
            // O caminho partilhado já foi criado por outra réplica.
        }
    }

    private void registerLocalReplica() throws KeeperException, InterruptedException {
        // Publica o endereço enquanto esta sessão estiver viva (nó efémero).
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

    private synchronized void registerLocalCandidate() throws KeeperException, InterruptedException {
        // Publica apenas o resumo do log e atualiza-o quando a sequência local muda.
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

    private void removeLocalCandidate(String path) throws KeeperException, InterruptedException {
        // Só apaga o candidato criado por esta sessão, nunca o de outra réplica.
        Stat stat = client.exists(path, false);
        if (stat != null && stat.getEphemeralOwner() == client.getSessionId()) {
            client.delete(path, stat.getVersion());
        }
    }

    /** Só publica o primary inicial uma vez; após expirar, não ressuscita sem uma eleição. */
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

    private void startElectionMonitor() {
        // Cada réplica verifica periodicamente se o nó de liderança desapareceu.
        electionThread = Thread.ofVirtual()
                .name("tfd-zookeeper-election-" + replica.shardId() + "-" + replica.replicaId())
                .start(this::electionLoop);
    }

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
     * Lê a época atual do shard. Corre em cada ronda do ciclo (250 ms), em todas as réplicas: é
     * assim que os backups ficam a saber de uma eleição e passam a rejeitar o líder antigo (I10).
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

    private void tryElectIfLeaderAbsent() throws KeeperException, InterruptedException {
        // Só há eleição quando não existe primary publicado no shard.
        int shardId = replica.shardId();
        if (client.exists(ZooKeeperPaths.leader(shardId), false) != null) {
            return;
        }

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

    @Override
    public PrimaryLocation location(int shardId, int replicaId) {
        // Lê o endereço HTTP registado para uma réplica que esteja ativa.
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

    @Override
    public LeadershipRecord leader(int shardId) {
        // Lê quem é o primary e em que época está a operar.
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

    @Override
    public boolean leadershipReady(int shardId, long epoch) {
        // Um estado de outra época ou ainda não pronto não autoriza encaminhamento.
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
     * I1: o primary só aceita escritas se houver pelo menos um backup registado como vivo.
     * Uma réplica só se regista depois de estar em dia (I16), por isso um backup registado
     * recebe todas as entradas pelo URB e grava-as mesmo que o primary falhe a seguir.
     * Sem nenhum backup, o primary entregaria sozinho e a escrita perdia-se no failover (I12).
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

    private void refreshAliveReplicas() throws InterruptedException, KeeperException {
        Set<Integer> aliveIds = new HashSet<>();
        for (String child : client.getChildren(ZooKeeperPaths.shardChildren(replica.shardId()), false)) {
            aliveIds.add(Integer.parseInt(child));
        }
        failureDetector.update(aliveIds);
    }

    /**
     * Lê quem é o líder e até onde vai o log dele, e passa isso ao StateTransfer, que pede as
     * entradas em falta se esta réplica estiver atrasada (I13, I16).
     */
    private void publishLeaderProgress() throws KeeperException, InterruptedException {
        LeadershipRecord leader = readLeaderOrNull();
        if (leader == null) {
            return;                                   // não há líder agora: tenta na ronda seguinte
        }
        stateTransfer.catchUp(leader.replicaId(), readProgress(leader.replicaId()));
    }

    /**
     * Reintegração (I16): no arranque e depois de a sessão expirar, a réplica só cria o nó
     * "estou vivo" quando tiver o mesmo log que o líder: a mesma última entrada e os mesmos
     * hashes (ver {@link ReplicaProgress}). Até lá, as outras continuam
     * a suspeitar dela e ignoram as suas mensagens do URB; só a transferência de estado passa.
     * Sem líder, espera: não há com quem se comparar. A eleição não precisa deste registo,
     * porque compara os logs publicados nos nós candidates (I12).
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

    /** O líder atual, ou null se não houver nenhum neste momento. */
    private LeadershipRecord readLeaderOrNull() throws KeeperException, InterruptedException {
        try {
            return LeadershipRecord.decode(
                    client.getData(ZooKeeperPaths.leader(replica.shardId()), false, null));
        } catch (KeeperException.NoNodeException noLeader) {
            return null;
        }
    }

    /** O progresso do log que uma réplica publicou no nó candidates. */
    private ReplicaProgress readProgress(int replicaId) throws KeeperException, InterruptedException {
        return ReplicaProgress.decode(
                client.getData(ZooKeeperPaths.candidate(replica.shardId(), replicaId), false, null));
    }

    /**
     * Só no líder: põe o leader-ready a true quando todos os backups vivos têm o log até à mesma
     * entrada que o líder (I13). Sem nenhum backup vivo, fica a false e o shard não aceita escritas (I14).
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

    private void ensureConnected() {
        // Falha de coordenação significa que não se pode confiar numa leitura de liderança.
        if (!connected || client == null || !client.getState().isConnected()) {
            throw new ShardUnavailableException("ligação ao ZooKeeper indisponível");
        }
    }

    @Override
    public synchronized void stop() {
        // Para o monitor e fecha a sessão, removendo os nós efémeros desta réplica.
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

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }
}
