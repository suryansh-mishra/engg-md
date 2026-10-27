package lld.m11.dedupeoutboxandsideeffects;

/** Three ways to combine "remember this id" and "do the effect". Only ATOMIC is correct under crashes. */
public final class Consumers {

    public enum Mode { DEDUPE_FIRST, EFFECT_FIRST, ATOMIC }

    private Consumers() {
    }

    public static void handle(ConsumerStore store, Mode mode, String messageId, long amount, Crash crash) {
        switch (mode) {
            case DEDUPE_FIRST -> {
                if (!store.markSeen(messageId)) {
                    return;
                }
                crash.at("between-dedupe-and-effect");
                store.apply(amount);
            }
            case EFFECT_FIRST -> {
                if (store.isSeen(messageId)) {
                    return;
                }
                store.apply(amount);
                crash.at("between-effect-and-dedupe");
                store.markSeen(messageId);
            }
            case ATOMIC -> store.markSeenAndApply(messageId, amount, crash);
        }
    }
}
