package pt.tfd.domain.exception;

// O shard não pode atender o pedido agora: primary desconhecido, liderança não comprovada, menos
// de duas réplicas sincronizadas (I14) ou replicação por terminar. Não prova que o primary falhou:
// o cliente pode repetir com o mesmo requestId. Corresponde ao 503 da API.
public class ShardUnavailableException extends TradingException {

    /**
     * Cria a recusa com o motivo, que aparece na mensagem ao cliente.
     *
     * @param reason motivo da indisponibilidade
     */
    public ShardUnavailableException(String reason) {
        super("Shard temporariamente indisponível: " + reason);
    }
}
