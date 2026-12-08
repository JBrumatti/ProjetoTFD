package pt.tfd.routing;

import java.net.http.HttpClient;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import pt.tfd.ReplicaLocation;
import pt.tfd.domain.exception.ShardUnavailableException;

/**
 * Reencaminha um pedido ao primary do shard e devolve a resposta dele sem a alterar.
 *
 * <ul>
 *   <li>O corpo segue igual, com o mesmo {@code requestId}: uma repetição continua a ter no
 *       máximo um efeito (I6).</li>
 *   <li>O estado HTTP e o corpo da resposta do primary passam sem alterações, incluindo os
 *       erros, por isso o cliente vê os mesmos erros distintos que veria no primary (I20).</li>
 *   <li>Se o primary não responder (ligação recusada, timeout), devolve 503. O timeout não prova
 *       que o primary falhou, nem que a operação não foi executada: o cliente repete com o mesmo
 *       {@code requestId}. O encaminhamento nunca marca uma réplica como falhada nem provoca uma
 *       mudança de líder (I21).</li>
 *   <li>Não há repetições automáticas: quem repete é o cliente. O cliente HTTP do JDK não
 *       repete pedidos POST por si.</li>
 *   <li>Há um limite de reencaminhamentos em curso por shard de destino. Quando está cheio, o
 *       pedido recebe logo 503, sem esperar. Assim, um primary pausado de um shard não prende
 *       todas as threads desta réplica, e os pedidos do outro shard continuam a ser atendidos
 *       (I15).</li>
 * </ul>
 */
@Component
public class RequestForwarder {

    /** Marca um pedido que já foi reencaminhado por outra réplica (ver {@link RequestRouter}). */
    public static final String FORWARDED_HEADER = "X-TFD-Forwarded";

    private static final Logger log = LoggerFactory.getLogger(RequestForwarder.class);

    private final RestClient http;
    private final int maxInFlightPerShard;
    private final Map<Integer, Semaphore> inFlight = new ConcurrentHashMap<>();

    @Autowired
    public RequestForwarder(RestClient.Builder builder, RoutingProperties routing) {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(routing.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(routing.readTimeout());
        this.http = builder.requestFactory(factory).build();
        this.maxInFlightPerShard = routing.maxInFlightPerShard();
    }

    /**
     * @param primary destino
     * @param method  método HTTP do pedido original
     * @param path    caminho do pedido original (ex.: {@code /users/42/buy})
     * @param body    corpo a enviar em JSON, ou {@code null} nas leituras
     * @return a resposta do primary: estado, corpo, {@code Content-Type} e {@code Retry-After}
     * @throws ShardUnavailableException se o primary não respondeu
     */
    public ResponseEntity<byte[]> forward(ReplicaLocation primary, HttpMethod method, String path, Object body) {
        Semaphore slots = inFlight.computeIfAbsent(primary.shardId(), s -> new Semaphore(maxInFlightPerShard));
        if (!slots.tryAcquire()) {
            log.warn("Demasiados pedidos em curso para o primary do shard {} ({}): {} {} recusado",
                    primary.shardId(), maxInFlightPerShard, method, path);
            throw new ShardUnavailableException("demasiados pedidos em curso para o primary do shard "
                    + primary.shardId() + "; repita o pedido com o mesmo requestId");
        }
        try {
            return send(primary, method, path, body);
        } finally {
            slots.release();
        }
    }

    private ResponseEntity<byte[]> send(ReplicaLocation primary, HttpMethod method, String path, Object body) {
        var uri = UriComponentsBuilder.fromUri(primary.httpUrl()).path(path).build().toUri();
        var request = http.method(method).uri(uri).header(FORWARDED_HEADER, "true");
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        try {
            return request.exchange((req, res) -> {
                var headers = new HttpHeaders();
                MediaType contentType = res.getHeaders().getContentType();
                if (contentType != null) {
                    headers.setContentType(contentType);
                }
                String retryAfter = res.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
                if (retryAfter != null) {
                    headers.set(HttpHeaders.RETRY_AFTER, retryAfter);
                }
                return new ResponseEntity<>(res.getBody().readAllBytes(), headers, res.getStatusCode());
            });
        } catch (RestClientException e) {
            log.warn("Sem resposta do primary do shard {} (réplica {}, {}) a {} {}: {}",
                    primary.shardId(), primary.replicaId(), primary.httpUrl(), method, path, e.getMessage());
            throw new ShardUnavailableException("o primary do shard " + primary.shardId()
                    + " não respondeu; repita o pedido com o mesmo requestId");
        }
    }
}
