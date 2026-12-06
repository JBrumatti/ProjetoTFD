package pt.tfd.storage;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Catálogo de ações com preços fixos. Igual em todas as réplicas. */
@Component
public class Catalog {

    private final SortedMap<String, BigDecimal> prices;

    @Autowired
    public Catalog(TradingDataProperties data) {
        this(data.catalog());
    }

    public Catalog(Map<String, BigDecimal> prices) {
        TreeMap<String, BigDecimal> normalized = new TreeMap<>();
        prices.forEach((symbol, price) -> normalized.put(symbol.trim().toUpperCase(Locale.ROOT), price));
        this.prices = Collections.unmodifiableSortedMap(normalized);
    }

    public Optional<BigDecimal> priceOf(String symbol) {
        return Optional.ofNullable(prices.get(symbol));
    }

    public SortedMap<String, BigDecimal> prices() {
        return prices;
    }
}
