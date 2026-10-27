package lld.m06.preconditionsnullsandoptional;

import java.util.Optional;
import java.util.function.Supplier;

/** Shows how eagerly evaluated defaults differ from lazy ones. Counters make the difference observable. */
public final class DefaultLookup {

    private DefaultLookup() {
    }

    /** Eager: the fallback expression is evaluated by the caller before this method runs. */
    public static <T> T eager(Optional<T> value, T fallback) {
        return value.orElse(fallback);
    }

    /** Lazy: the supplier runs only when the Optional is empty. */
    public static <T> T lazy(Optional<T> value, Supplier<? extends T> fallback) {
        return value.orElseGet(fallback);
    }

    /** Absence is a caller error here, so convert it to an exception with context. */
    public static <T> T required(Optional<T> value, String what) {
        return value.orElseThrow(() -> new IllegalStateException("missing " + what));
    }
}
