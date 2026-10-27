package lld.m05.observerandeventlisteners;

/** Handle returned by subscribe. Closing it twice is harmless, so try-with-resources and explicit cancel can mix. */
public interface Subscription extends AutoCloseable {
    void cancel();

    boolean isActive();

    @Override
    default void close() {
        cancel();
    }
}
