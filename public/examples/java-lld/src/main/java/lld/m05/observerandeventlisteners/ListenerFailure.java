package lld.m05.observerandeventlisteners;

public record ListenerFailure<E>(Listener<E> listener, E event, RuntimeException cause) {
}
