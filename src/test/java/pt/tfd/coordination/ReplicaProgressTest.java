package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.storage.SequencedTrade;

class ReplicaProgressTest {

    @Test
    void roundTripsAnEmptyLogReport() {
        ReplicaProgress original = ReplicaProgress.fromLog(2, List.of());

        assertThat(ReplicaProgress.decode(original.encode())).isEqualTo(original);
    }

    @Test
    void encodesOnlyProgressAndDigestsAndPreservesTheLogPrefix() {
        var entry = new SequencedTrade(1, new TradeResult("42-1", "r1", 42, Side.BUY,
                "ACME", 1, new BigDecimal("100.00"), new BigDecimal("100.00"), new BigDecimal("900.00")));
        ReplicaProgress original = ReplicaProgress.fromLog(2, List.of(entry));

        ReplicaProgress decoded = ReplicaProgress.decode(original.encode());

        assertThat(decoded).isEqualTo(original);
        assertThat(ReplicaProgress.fromLog(3, List.of()).isPrefixOf(decoded)).isTrue();
    }
}
