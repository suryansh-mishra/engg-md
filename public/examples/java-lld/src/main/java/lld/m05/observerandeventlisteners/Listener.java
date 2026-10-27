package lld.m05.observerandeventlisteners;

@FunctionalInterface
public interface Listener<E> {
    void onEvent(E event);
}
