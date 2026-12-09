package pt.tfd;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "tfd.replica.replica-id=2",
        "tfd.replica.shard-id=1",
        "tfd.replica.peers=1@shard1-r1:9000,3@shard1-r3:9000",
        "tfd.replica.data-dir=target/test-data"
})
class TfdApplicationTests {

    @Autowired
    private ReplicaProperties props;

    @Test
    void contextLoadsAndBindsReplicaProperties() {
        assertThat(props.replicaId()).isEqualTo(2);
        assertThat(props.shardId()).isEqualTo(1);
        assertThat(props.peers()).containsExactly("1@shard1-r1:9000", "3@shard1-r3:9000");
        assertThat(props.httpUrl()).isEqualTo("http://localhost:8080");
    }
}
