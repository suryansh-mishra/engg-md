package lld.m02.recordsenumsandsealedtypes;

/**
 * An enum is a closed set of instances created once by the class itself. Each constant can
 * carry data and behavior; {@code switch} over an enum without {@code default} is also
 * exhaustive in the compiler's eyes for the switch <em>expression</em> form.
 */
public enum Priority {
    LOW(1),
    NORMAL(5),
    URGENT(10);

    private final int weight;

    Priority(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    public static Priority fromWeight(int weight) {
        for (Priority priority : values()) {
            if (priority.weight == weight) {
                return priority;
            }
        }
        throw new IllegalArgumentException("no priority with weight " + weight);
    }

    public String label() {
        return switch (this) {
            case LOW -> "can wait";
            case NORMAL -> "this week";
            case URGENT -> "today";
        };
    }
}
