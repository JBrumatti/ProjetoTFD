package pt.tfd.api;

import java.math.BigDecimal;
import java.util.SortedMap;
import pt.tfd.domain.model.Portfolio;

/** Saldo e quantidade de cada ação detida. */
public record PortfolioResponse(long userId, BigDecimal balance, SortedMap<String, Long> positions) {

    static PortfolioResponse from(Portfolio p) {
        return new PortfolioResponse(p.userId(), p.balance(), p.positions());
    }
}
