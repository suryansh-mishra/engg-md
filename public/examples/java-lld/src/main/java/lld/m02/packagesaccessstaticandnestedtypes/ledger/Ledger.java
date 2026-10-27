package lld.m02.packagesaccessstaticandnestedtypes.ledger;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A running list of postings in minor units. Demonstrates access levels and the four kinds of
 * nested or static members the lesson covers.
 *
 * <p><strong>Not thread-safe.</strong> The static counter is also unsynchronized shared state,
 * which is exactly the hazard the lesson names.
 */
public final class Ledger {

    /** A static constant: one value for the whole class, set at class initialization. */
    public static final long MAX_POSTING_CENTS = 1_000_000_00L;

    private static int ledgersCreated; // static mutable state: shared by every Ledger

    private final String name;
    private final List<Posting> postings = new ArrayList<>(); // private: only this class

    private Ledger(String name) {
        this.name = name;
        ledgersCreated++;
    }

    public static Ledger named(String name) {
        return new Ledger(Objects.requireNonNull(name, "name"));
    }

    public static int ledgersCreated() {
        return ledgersCreated;
    }

    public static void resetCreatedCountForTests() {
        ledgersCreated = 0;
    }

    public String name() {
        return name;
    }

    public void post(String account, long cents) {
        if (cents == 0 || Math.abs(cents) > MAX_POSTING_CENTS) {
            throw new IllegalArgumentException("cents out of range: " + cents);
        }
        postings.add(new Posting(Objects.requireNonNull(account, "account"), cents));
    }

    public int size() {
        return postings.size();
    }

    /** Package-private: visible to code in this package, for example tests and sibling classes. */
    List<Posting> postingsSnapshot() {
        return List.copyOf(postings);
    }

    /**
     * An <em>inner</em> (non-static) class: every Cursor holds a hidden reference to the
     * Ledger that created it, so it can read the ledger's private state.
     */
    public final class Cursor {
        private int position;

        public boolean hasNext() {
            return position < postings.size(); // reads the outer instance's field
        }

        public String next() {
            return postings.get(position++).describe();
        }
    }

    public Cursor cursor() {
        return new Cursor();
    }

    /** A <em>static nested</em> class: no hidden outer reference; it is just a namespaced class. */
    public static final class Builder {
        private final Ledger ledger;

        public Builder(String name) {
            this.ledger = new Ledger(name);
        }

        public Builder post(String account, long cents) {
            ledger.post(account, cents);
            return this;
        }

        public Ledger build() {
            return ledger;
        }
    }
}
