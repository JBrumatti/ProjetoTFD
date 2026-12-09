package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import pt.tfd.domain.model.Side;
import pt.tfd.domain.model.TradeResult;
import pt.tfd.storage.SequencedTrade;

class LogElectionPolicyTest {

    @Test
    void choosesTheLongerLogWhenTheShorterLogIsItsPrefix() {
        SequencedTrade first = trade(1, "r1");
        SequencedTrade second = trade(2, "r2");
        ReplicaProgress backup2 = ReplicaProgress.fromLog(2, List.of(first, second));
        ReplicaProgress backup3 = ReplicaProgress.fromLog(3, List.of(first));

        var decision = LogElectionPolicy.choose(List.of(backup3, backup2), 1).orElseThrow();

        assertThat(decision.leaderReplicaId()).isEqualTo(2);
        assertThat(decision.leaderSequence()).isEqualTo(2);
        assertThat(decision.backupsAlreadyMatch()).isFalse();
    }

    @Test
    void choosesLowestIdWhenBothBackupsHaveTheSameLog() {
        List<SequencedTrade> sameLog = List.of(trade(1, "r1"));
        ReplicaProgress backup2 = ReplicaProgress.fromLog(2, sameLog);
        ReplicaProgress backup3 = ReplicaProgress.fromLog(3, sameLog);

        var decision = LogElectionPolicy.choose(List.of(backup3, backup2), 1).orElseThrow();

        assertThat(decision.leaderReplicaId()).isEqualTo(2);
        assertThat(decision.backupsAlreadyMatch()).isTrue();
    }

    @Test
    void refusesElectionWhenEqualLengthLogsDiverge() {
        ReplicaProgress backup2 = ReplicaProgress.fromLog(2, List.of(trade(1, "r1")));
        ReplicaProgress backup3 = ReplicaProgress.fromLog(3, List.of(trade(1, "different")));

        assertThat(LogElectionPolicy.choose(List.of(backup2, backup3), 1)).isEmpty();
    }

    @Test
    void refusesElectionWhenTheShorterLogIsNotAPrefix() {
        ReplicaProgress backup2 = ReplicaProgress.fromLog(2, List.of(trade(1, "a"), trade(2, "b")));
        ReplicaProgress backup3 = ReplicaProgress.fromLog(3, List.of(trade(1, "different")));

        assertThat(LogElectionPolicy.choose(List.of(backup2, backup3), 1)).isEmpty();
    }

    @Test
    void refusesElectionWithoutBothBackups() {
        assertThat(LogElectionPolicy.choose(List.of(ReplicaProgress.fromLog(2, List.of())), 1)).isEmpty();
    }

    private static SequencedTrade trade(long sequence, String requestId) {
        TradeResult result = new TradeResult("42-" + sequence, requestId, 42, Side.BUY,
                "ACME", 1, new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("900"));
        return new SequencedTrade(sequence, result);
    }
}
