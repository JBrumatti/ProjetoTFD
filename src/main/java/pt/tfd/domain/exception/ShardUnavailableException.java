package pt.tfd.domain.exception;

/**
 * O shard não pode aceitar o pedido de momento (sem primary válido ou sem duas réplicas
 * sincronizadas, I14). Não prova que o primary falhou: o cliente pode repetir o pedido com o
 * mesmo {@code requestId}. Será lançada pela camada de replicação.
 */
public class ShardUnavailableException extends TradingException {

    public ShardUnavailableException(String reason) {
        super("Shard temporariamente indisponível: " + reason);
    }
}
