package lld.cases.expenses;

/** {@code from} pays {@code to} an amount in minor units. Used for recorded settlements and for suggestions. */
public record Transfer(String from, String to, long amount) {
    public Transfer {
        if (from.equals(to)) {
            throw new IllegalArgumentException("cannot transfer to oneself: " + from);
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("transfer amount must be positive: " + amount);
        }
    }
}
