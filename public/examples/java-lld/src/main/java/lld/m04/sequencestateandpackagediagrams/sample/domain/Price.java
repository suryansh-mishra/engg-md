package lld.m04.sequencestateandpackagediagrams.sample.domain;

/** Domain layer of the package-diagram sample: pure rules, imports nothing from its siblings. */
public record Price(long cents) {
    public Price {
        if (cents < 0) {
            throw new IllegalArgumentException("price must not be negative");
        }
    }

    public Price plus(Price other) {
        return new Price(Math.addExact(cents, other.cents));
    }
}
