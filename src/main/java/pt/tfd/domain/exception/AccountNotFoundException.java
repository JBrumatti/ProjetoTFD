package pt.tfd.domain.exception;

public class AccountNotFoundException extends TradingException {

    /**
     * Cria a recusa para uma conta que não existe.
     *
     * @param userId conta pedida
     */
    public AccountNotFoundException(long userId) {
        super("Conta inexistente: " + userId);
    }
}
