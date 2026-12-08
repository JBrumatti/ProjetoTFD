package pt.tfd.communication;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Canal TCP ponto a ponto com retransmissão até ACK e entrega única em memória.
 * A identidade da mensagem é fornecida pela camada superior e não é inferida do payload.
 */
public final class ReliableTcpChannel implements AutoCloseable {

    private static final int MAGIC = 0x54464431;
    private static final byte DATA = 1;
    private static final byte ACK = 2;
    private static final int MAX_MESSAGE_BYTES = 16 * 1024 * 1024;
    private static final Duration RETRY_DELAY = Duration.ofMillis(100);

    private final int localPort;
    private final BiConsumer<UUID, byte[]> deliveryHandler;
    private final Set<UUID> delivered = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile ServerSocket serverSocket;
    private volatile Thread acceptThread;

    public ReliableTcpChannel(int localPort, BiConsumer<UUID, byte[]> deliveryHandler) {
        if (localPort < 0 || localPort > 65535) {
            throw new IllegalArgumentException("Porta TCP inválida");
        }
        this.localPort = localPort;
        this.deliveryHandler = java.util.Objects.requireNonNull(deliveryHandler, "deliveryHandler");
    }

    /** Inicia o servidor; a porta 0 permite ao sistema operativo escolher uma porta. */
    public synchronized void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ServerSocket listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(localPort));
            serverSocket = listener;
            acceptThread = Thread.ofVirtual().name("tfd-tcp-accept-" + listener.getLocalPort()).start(this::acceptLoop);
        } catch (IOException exception) {
            running.set(false);
            listener.close();
            throw exception;
        }
    }

    public int localPort() {
        ServerSocket listener = serverSocket;
        if (listener == null || !listener.isBound()) {
            throw new IllegalStateException("Canal ainda não iniciado");
        }
        return listener.getLocalPort();
    }

    /**
     * Envia e repete a mesma identidade até receber ACK. Interrupção cancela o envio;
     * uma falha de ligação não é interpretada como prova de falha do peer.
     */
    public void send(PeerAddress peer, UUID messageId, byte[] payload) throws InterruptedException {
        java.util.Objects.requireNonNull(peer, "peer");
        java.util.Objects.requireNonNull(messageId, "messageId");
        java.util.Objects.requireNonNull(payload, "payload");
        if (payload.length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Mensagem excede o limite de " + MAX_MESSAGE_BYTES + " bytes");
        }
        while (!Thread.currentThread().isInterrupted()) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(peer.host(), peer.port()), 500);
                socket.setSoTimeout(1000);
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                output.writeInt(MAGIC);
                output.writeByte(DATA);
                output.writeLong(messageId.getMostSignificantBits());
                output.writeLong(messageId.getLeastSignificantBits());
                output.writeInt(payload.length);
                output.write(payload);
                output.flush();

                DataInputStream input = new DataInputStream(socket.getInputStream());
                if (input.readInt() == MAGIC && input.readByte() == ACK
                        && input.readLong() == messageId.getMostSignificantBits()
                        && input.readLong() == messageId.getLeastSignificantBits()) {
                    return;
                }
            } catch (IOException ignored) {
                // O peer pode estar atrasado ou a ligação pode ter perdido a resposta; repetir.
            }
            TimeUnit.MILLISECONDS.sleep(RETRY_DELAY.toMillis());
        }
        throw new InterruptedException("Envio TCP interrompido");
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                Thread.ofVirtual().name("tfd-tcp-message").start(() -> handle(socket));
            } catch (SocketException exception) {
                if (running.get()) {
                    // A falha transitória do accept não termina o serviço.
                    Thread.yield();
                }
            } catch (IOException exception) {
                if (running.get()) {
                    Thread.yield();
                }
            }
        }
    }

    private void handle(Socket socket) {
        try (socket;
             DataInputStream input = new DataInputStream(socket.getInputStream());
             DataOutputStream output = new DataOutputStream(socket.getOutputStream())) {
            if (input.readInt() != MAGIC || input.readByte() != DATA) {
                return;
            }
            UUID messageId = new UUID(input.readLong(), input.readLong());
            int length = input.readInt();
            if (length < 0 || length > MAX_MESSAGE_BYTES) {
                return;
            }
            byte[] payload = input.readNBytes(length);
            if (payload.length != length) {
                return;
            }
            synchronized (delivered) {
                if (!delivered.contains(messageId)) {
                    deliveryHandler.accept(messageId, payload);
                    delivered.add(messageId);
                }
            }
            output.writeInt(MAGIC);
            output.writeByte(ACK);
            output.writeLong(messageId.getMostSignificantBits());
            output.writeLong(messageId.getLeastSignificantBits());
            output.flush();
        } catch (IOException | RuntimeException ignored) {
            // Sem ACK, o emissor retransmite; uma entrega não aceite não fica deduplicada.
        }
    }

    @Override
    public synchronized void close() throws IOException {
        running.set(false);
        ServerSocket listener = serverSocket;
        if (listener != null) {
            listener.close();
        }
        Thread thread = acceptThread;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
