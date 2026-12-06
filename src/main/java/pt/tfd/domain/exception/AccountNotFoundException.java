package pt.tfd.domain.exception;

public class AccountNotFoundException extends TradingException {

    public AccountNotFoundException(long userId) {
        super("Conta inexistente: " + userId);
    }
}
