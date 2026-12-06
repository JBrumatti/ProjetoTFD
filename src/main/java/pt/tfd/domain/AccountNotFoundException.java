package pt.tfd.domain;

public class AccountNotFoundException extends TradingException {

    public AccountNotFoundException(long userId) {
        super("Conta inexistente: " + userId);
    }
}
