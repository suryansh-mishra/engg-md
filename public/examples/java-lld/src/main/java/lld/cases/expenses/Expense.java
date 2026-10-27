package lld.cases.expenses;

import java.util.Map;
import java.util.TreeMap;
import java.util.Collections;

/**
 * An immutable fact: {@code payer} paid {@code total} minor units and each member in {@code shares} owes their share.
 * The constructor enforces conservation: shares are non-negative and sum exactly to the total.
 */
public record Expense(long id, String payer, long total, Map<String, Long> shares, String description) {
    public Expense {
        if (total <= 0) {
            throw new IllegalArgumentException("total must be positive: " + total);
        }
        long sum = 0;
        for (long share : shares.values()) {
            if (share < 0) {
                throw new IllegalArgumentException("negative share");
            }
            sum = Math.addExact(sum, share);
        }
        if (sum != total) {
            throw new IllegalArgumentException("shares sum to " + sum + " but total is " + total);
        }
        shares = Collections.unmodifiableMap(new TreeMap<>(shares));
    }
}
