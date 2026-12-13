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
import pt.tfd.domain.exception.ShardUnavailableException;

// Reencaminha um pedido ao primary do shard e devolve a resposta dele sem a alterar.
//
// - O corpo segue igual, com o mesmo requestId: uma repetição continua a ter no máximo um
//   efeito (I6).
// - O estado e o corpo da resposta passam sem alterações, incluindo os erros, por isso o cliente
//   vê os mesmos erros que veria no primary (I20).
// - Se o primary não responder (ligação recusada, timeout), devolve 503. Isso não prova que o
//   primary falhou nem que a operação não foi executada: o cliente repete com o mesmo requestId.
//   O encaminhamento nunca marca uma réplica como falhada nem provoca uma mudança de líder (I21).
// - Não há repetições automáticas: quem repete é o cliente.
// - Há um limite de reencaminhamentos em curso por shard de destino. Um primary pausado aceita
//   ligações mas não responde, e prende uma thread por pedido até ao timeout. Com o limite cheio,
//   o pedido recebe logo 503, e as threads livres continuam a servir o outro shard (I15).
@Component
public class RequestForwarder {

    // Marca um pedido que já foi reencaminhado por outra réplica (ver RequestRouter).
    public static final String FORWARDED_HEADER = "X-TFD-Forwarded";

    private static final Logger log = LoggerFactory.getLogger(RequestForwarder.class);

    private final RestClient http;
    private final int maxInFlightPerShard;
    private final Map<Integer, Semaphore> inFlight = new ConcurrentHashMap<>();

    /**
     * Cria o cliente HTTP com os timeouts da configuração e sem seguir redirecionamentos.
     *
     * @param builder construtor do RestClient do Spring
     * @param routing configuração do encaminhamento
     */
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
     * Reencaminha o pedido ao primary, se houver lugar no limite do shard. Lança
     * ShardUnavailableException se o limite está cheio ou se não houve resposta.
     *
     * @param primary destino
     * @param method método HTTP do pedido original
     * @param path caminho do pedido original (ex.: /users/42/buy)
     * @param body corpo em JSON, ou null nas leituras
     */
    public ResponseEntity<byte[]> forward(PrimaryLocation primary, HttpMethod method, String path, Object body) {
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

    /**
     * Envia o pedido e copia o estado, o corpo, o Content-Type e o Retry-After da resposta.
     *
     * @param primary destino
     * @param method método HTTP
     * @param path caminho do pedido
     * @param body corpo em JSON, ou null
     */
    private ResponseEntity<byte[]> send(PrimaryLocation primary, HttpMethod method, String path, Object body) {
        var uri = UriComponentsBuilder.fromUri(primary.httpUrl()).path(path).build().toUri();
        var request = http.method(method).uri(uri).header(FORWARDED_HEADER, "true");
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        try {
            // exchange() não lança exceção nos 4xx/5xx: os erros do primary passam tal como vieram.
            // Só se copiam estes dois cabeçalhos. Copiar todos traria, por exemplo, um
            // Content-Length ou Transfer-Encoding que deixa de bater certo com a resposta nova.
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
            // Sem resposta (ligação recusada, timeout, ligação cortada). Não se sabe se o primary
            // executou a operação, por isso não se conclui nada sobre ele (I21).
            log.warn("Sem resposta do primary do shard {} (réplica {}, {}) a {} {}: {}",
                    primary.shardId(), primary.replicaId(), primary.httpUrl(), method, path, e.getMessage());
            throw new ShardUnavailableException("o primary do shard " + primary.shardId()
                    + " não respondeu; repita o pedido com o mesmo requestId");
        }
    }
}
