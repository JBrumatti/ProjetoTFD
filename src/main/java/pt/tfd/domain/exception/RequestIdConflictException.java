package pt.tfd.domain.exception;

// requestId já usado na conta com parâmetros diferentes (I7).
public class RequestIdConflictException extends TradingException {

    /**
     * Cria a recusa para um requestId repetido com outros parâmetros.
     *
     * @param userId conta
     * @param requestId identificador repetido
     */
    public RequestIdConflictException(long userId, String requestId) {
        super("O requestId " + requestId + " já foi usado na conta " + userId
                + " com parâmetros diferentes");
    }
}
