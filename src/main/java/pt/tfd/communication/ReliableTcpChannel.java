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
import java.util.function.Consumer;

// Canal TCP ponto a ponto com retransmissão até ao ACK e entrega única. É a base do URB.
//
// - Cada envio abre uma ligação nova e manda: MAGIC, tipo (DATA), identificador da mensagem,
//   tamanho e payload. O recetor entrega o payload à camada de cima e responde com um ACK com o
//   mesmo identificador.
// - O ACK só segue depois de a camada de cima aceitar a mensagem. Quer dizer "entregue ao URB",
//   não "persistida".
// - O identificador vem da camada de cima, não é calculado a partir do payload. As mensagens já
//   entregues ficam num conjunto em memória, que nunca é limpo e se perde num reinício: a camada
//   de cima também tem de tolerar repetições.
// - Uma ligação que falha ou demora não prova que o outro processo falhou: o envio simplesmente
//   repete.
public final class ReliableTcpChannel implements AutoCloseable {

    // "TFD1" em ASCII: identifica as mensagens deste protocolo.
    private static final int MAGIC = 0x54464431;
    private static final byte DATA = 1;
    private static final byte ACK = 2;
    private static final int MAX_MESSAGE_BYTES = 16 * 1024 * 1024;
    // Pausa entre tentativas de envio.
    private static final Duration RETRY_DELAY = Duration.ofMillis(100);

    private final int localPort;
    private final Consumer<byte[]> deliveryHandler;
    private final Set<UUID> delivered = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile ServerSocket serverSocket;
    private volatile Thread acceptThread;

    /**
     * Cria o canal, ainda sem abrir a porta.
     *
     * @param localPort porta onde escuta, ou 0 para o sistema escolher
     * @param deliveryHandler recebe cada mensagem nova, uma única vez
     */
    public ReliableTcpChannel(int localPort, Consumer<byte[]> deliveryHandler) {
        if (localPort < 0 || localPort > 65535) {
            throw new IllegalArgumentException("Porta TCP inválida");
        }
        this.deliveryHandler = deliveryHandler;
        this.localPort = localPort;
    }

    /** Abre a porta e começa a aceitar ligações. Chamar outra vez não faz nada. */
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

    /** Devolve a porta onde o canal escuta. Útil quando se pediu a porta 0. */
    public int localPort() {
        ServerSocket listener = serverSocket;
        if (listener == null || !listener.isBound()) {
            throw new IllegalStateException("Canal ainda não iniciado");
        }
        return listener.getLocalPort();
    }

    /**
     * Envia a mensagem e repete, com o mesmo identificador, até receber o ACK. Bloqueia até lá. Só
     * pára se a thread for interrompida, e nesse caso lança InterruptedException.
     *
     * @param peer destino
     * @param messageId identificador da mensagem, igual em todas as repetições
     * @param payload conteúdo, no máximo 16 MiB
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
                // 500 ms para ligar e 1 s à espera do ACK; depois repete.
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

    /**
     * Aceita ligações enquanto o canal está aberto, e trata cada uma numa thread virtual própria.
     */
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

    /**
     * Lê uma mensagem, entrega-a se ainda não foi entregue e responde com o ACK. Uma mensagem mal
     * formada é ignorada, sem ACK.
     *
     * @param socket ligação aceite
     */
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
            // Sob o lock, para duas cópias da mesma mensagem não serem entregues ao mesmo tempo. Só
            // fica marcada como entregue se a camada de cima a aceitar sem erro.
            synchronized (delivered) {
                if (!delivered.contains(messageId)) {
                    deliveryHandler.accept(payload);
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

    /** Fecha a porta e pára de aceitar ligações. */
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
