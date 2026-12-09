package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LogElectionPolicyTest {

    @Test
    void electsLowestIdWhenBothBackupLogsAreEmpty() {
        assertThat(LogElectionPolicy.choose(
                List.of(new ReplicaProgress(3, 0), new ReplicaProgress(2, 0)), 1))
                .hasValue(2);
    }

    @Test
    void refusesElectionWhenEitherBackupHasAnUnverifiedNonemptyLog() {
        assertThat(LogElectionPolicy.choose(
                List.of(new ReplicaProgress(2, 4), new ReplicaProgress(3, 3)), 1))
                .isEmpty();
    }

    @Test
    void refusesElectionWithoutBothBackups() {
        assertThat(LogElectionPolicy.choose(List.of(new ReplicaProgress(2, 0)), 1))
                .isEmpty();
    }
}
