package pt.tfd.replication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pt.tfd.coordination.ReplicaProgress;
import pt.tfd.replication.urb.Fifo;
import pt.tfd.replication.urb.Urb;
import pt.tfd.storage.Ledger;
import pt.tfd.storage.SequencedTrade;

// Transferência de estado (I13, I16): uma réplica atrasada pede ao líder as entradas que lhe
// faltam e aplica-as pelo FIFO, por ordem. Só o faz se o seu log for um prefixo do log do líder.
@Component
public class StateTransfer {

    private static final Logger log = LoggerFactory.getLogger(StateTransfer.class);

    private final Urb urb;
    private final Fifo fifo;
    private final Ledger ledger;
    // Para avisar da divergência uma vez, e não a cada ronda.
    private boolean divergenceReported;

    /**
     * Cria a transferência de estado e regista-se no URB para receber as mensagens SYNC.
     *
     * @param urb URB desta réplica
     * @param fifo camada FIFO, onde entram as entradas recebidas
     * @param ledger log local
     */
    @Autowired
    public StateTransfer(Urb urb, Fifo fifo, Ledger ledger) {
        this.urb = urb;
        this.fifo = fifo;
        this.ledger = ledger;

        urb.setSyncHandler(this::onMessage);
    }

    /**
     * Trata uma mensagem SYNC: um pedido de entradas ou uma entrada recebida.
     *
     * @param m mensagem recebida
     */
    void onMessage(ReplicationMessage m) {
        switch (m.type()) {
            case SYNC_REQUEST -> sendLogAfter(m.senderId(), m.sequenceNumber());
            case SYNC_ENTRY   -> fifo.acceptSynced(m.sequenceNumber(), m.trade());
            default -> throw new IllegalArgumentException("Unexpected value: " + m.type());
        }
    }

    /**
     * Envia à réplica atrasada as entradas do log local depois da sequência indicada.
     *
     * @param to réplica que pediu
     * @param after última sequência que ela já tem
     */
    private void sendLogAfter(int to, long after) {
        for (SequencedTrade e : ledger.logEntries())
            if (e.sequence() > after)
                urb.send(
                    to,
                    new ReplicationMessage(ReplicationMessage.Type.SYNC_ENTRY, urb.selfId(), e.sequence(), fifo.installedEpoch(), e.result())
                );
    }

    /**
     * Chamado em cada ronda do ciclo de coordenação. Se o log local é um prefixo do log do líder e
     * está atrasado, pede-lhe as entradas que faltam (I16). Se os logs divergem, não sincroniza.
     *
     * @param leaderId líder atual
     * @param leader progresso publicado pelo líder
     */
    public void catchUp(int leaderId, ReplicaProgress leader) {
        if (leaderId == urb.selfId())
            return;

        // I16: compara os hashes. Os logs só são compatíveis se um for o início do outro.
        ReplicaProgress mine = ReplicaProgress.fromLog(urb.selfId(), ledger.logEntries());
        if (!mine.isPrefixOf(leader) && !leader.isPrefixOf(mine)) {
            if (!divergenceReported) {                    // avisa uma vez, não a cada 250 ms
                log.error("O log da réplica {} diverge do log do líder {}: não sincroniza nem se reintegra",
                        urb.selfId(), leaderId);
                divergenceReported = true;
            }
            return;
        }
        divergenceReported = false;

        if (mine.lastSequence() >= leader.lastSequence())
            return;                                       // já está em dia

//        if (pediHaMenosDe1s())
//            return;                              // não inundar o líder

        urb.send(
            leaderId,
            new ReplicationMessage(
                    ReplicationMessage.Type.SYNC_REQUEST,
                    urb.selfId(),
                    mine.lastSequence(),
                    fifo.installedEpoch(),
                    null
            )
        );
    }
}
