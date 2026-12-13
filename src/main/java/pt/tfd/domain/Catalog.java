package pt.tfd.domain;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

// Catálogo de ações com preços fixos, igual em todas as réplicas. Os símbolos são guardados em maiúsculas.
@Component
public class Catalog {

    private final SortedMap<String, BigDecimal> prices;

    /**
     * Lê o catálogo da configuração (usado pelo Spring).
     *
     * @param data dados fixos do sistema
     */
    @Autowired
    public Catalog(TradingDataProperties data) {
        this(data.catalog());
    }

    /**
     * Cria o catálogo, com os símbolos passados a maiúsculas.
     *
     * @param prices preço unitário por símbolo
     */
    public Catalog(Map<String, BigDecimal> prices) {
        TreeMap<String, BigDecimal> normalized = new TreeMap<>();
        prices.forEach((symbol, price) -> normalized.put(symbol.trim().toUpperCase(Locale.ROOT), price));
        this.prices = Collections.unmodifiableSortedMap(normalized);
    }

    /**
     * Devolve o preço da ação, ou vazio se o símbolo não existe.
     *
     * @param symbol símbolo em maiúsculas
     */
    public Optional<BigDecimal> priceOf(String symbol) {
        return Optional.ofNullable(prices.get(symbol));
    }

    /** Devolve todos os preços, por ordem de símbolo. */
    public SortedMap<String, BigDecimal> prices() {
        return prices;
    }
}
