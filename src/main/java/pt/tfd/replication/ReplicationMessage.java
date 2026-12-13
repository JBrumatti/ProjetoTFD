package pt.tfd.replication;

import pt.tfd.domain.model.TradeResult;

// Mensagem trocada entre as réplicas de um shard.
//
// - MSG: entrada do log, difundida pelo URB.
// - ACK: confirma a receção de uma MSG.
// - SYNC_REQUEST: uma réplica atrasada pede as entradas depois de sequenceNumber.
// - SYNC_ENTRY: uma entrada enviada em resposta.
//
// O trade é null nos ACK e nos SYNC_REQUEST.
public record ReplicationMessage(
        Type type,
        int senderId,
        long sequenceNumber,
        long epoch,
        TradeResult trade
) {
    public enum Type { MSG, ACK, SYNC_REQUEST, SYNC_ENTRY }
    /** Devolve a identidade da mensagem: época e número de sequência. */
    public Key key() { return new Key(epoch, sequenceNumber); }
    // Identidade de uma mensagem no URB e no FIFO.
    public record Key(long epoch, long sequenceNumber){}
}
