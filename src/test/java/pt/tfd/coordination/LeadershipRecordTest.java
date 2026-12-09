package pt.tfd.coordination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LeadershipRecordTest {

    @Test
    void roundTripsReplicaAndEpoch() {
        var record = new LeadershipRecord(3, 12);

        assertThat(LeadershipRecord.decode(record.encode())).isEqualTo(record);
    }

    @Test
    void rejectsMalformedLeadershipData() {
        assertThatThrownBy(() -> LeadershipRecord.decode("3".getBytes()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LeadershipRecord(0, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
