package pt.tfd.domain.exception;

/** {@code requestId} já registado na conta com parâmetros diferentes (I7). */
public class RequestIdConflictException extends TradingException {

    public RequestIdConflictException(long userId, String requestId) {
        super("O requestId " + requestId + " já foi usado na conta " + userId
                + " com parâmetros diferentes");
    }
}
