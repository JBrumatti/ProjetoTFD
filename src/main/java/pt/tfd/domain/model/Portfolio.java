package pt.tfd.domain.model;

import java.math.BigDecimal;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.Collections;

// Fotografia da carteira de uma conta: saldo e quantidade de cada ação.
// Só aparecem os símbolos com quantidade positiva.
public record Portfolio(long userId, BigDecimal balance, SortedMap<String, Long> positions) {

    /**
     * Cria a carteira com uma cópia ordenada e imutável das posições.
     *
     * @param userId conta
     * @param balance saldo
     * @param positions quantidade por símbolo
     */
    public Portfolio(long userId, BigDecimal balance, Map<String, Long> positions) {
        this(userId, balance, Collections.unmodifiableSortedMap(new TreeMap<>(positions)));
    }

    /**
     * Devolve a quantidade detida da ação, ou 0.
     *
     * @param symbol símbolo em maiúsculas
     */
    public long quantityOf(String symbol) {
        return positions.getOrDefault(symbol, 0L);
    }
}
