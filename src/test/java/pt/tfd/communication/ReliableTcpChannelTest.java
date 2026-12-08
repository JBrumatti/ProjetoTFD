package pt.tfd.communication;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ReliableTcpChannelTest {

    @Test
    void redeliveryOfSameMessageIdRunsHandlerOnlyOnce() throws Exception {
        AtomicInteger deliveries = new AtomicInteger();
        try (ReliableTcpChannel receiver = new ReliableTcpChannel(0, (id, payload) -> deliveries.incrementAndGet())) {
            receiver.start();
            PeerAddress address = new PeerAddress(2, "127.0.0.1", receiver.localPort());
            UUID messageId = UUID.randomUUID();
            try (ReliableTcpChannel sender = new ReliableTcpChannel(0, (id, payload) -> { })) {
                sender.send(address, messageId, new byte[] {1, 2, 3});
                sender.send(address, messageId, new byte[] {1, 2, 3});
            }
        }
        assertThat(deliveries).hasValue(1);
    }

    @Test
    void retriesWhenReceiverDoesNotAcceptFirstAttempt() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch accepted = new CountDownLatch(1);
        try (ReliableTcpChannel receiver = new ReliableTcpChannel(0, (id, payload) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("falha transitória no tratamento");
            }
            accepted.countDown();
        })) {
            receiver.start();
            try (ReliableTcpChannel sender = new ReliableTcpChannel(0, (id, payload) -> { })) {
                sender.send(new PeerAddress(2, "127.0.0.1", receiver.localPort()), UUID.randomUUID(), new byte[] {7});
            }
            assertThat(accepted.await(1, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(attempts).hasValue(2);
    }

    @Test
    void parsesConfiguredPeerAddress() {
        assertThat(PeerAddress.parse("3@replica3:9000"))
                .isEqualTo(new PeerAddress(3, "replica3", 9000));
    }
}
