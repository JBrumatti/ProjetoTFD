package pt.tfd.replication;

import pt.tfd.domain.model.TradeResult;

public record ReplicationMessage(
        Type type,
        int senderId,
        long sequenceNumber,
        long epoch,
        TradeResult trade
) {
    public enum Type { MSG, ACK, SYNC_REQUEST, SYNC_ENTRY, SYNC_DONE }
    public Key key() { return new Key(epoch, sequenceNumber); }
    public record Key(long epoch, long sequenceNumber){}
}
