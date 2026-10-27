package lld.m05.liskovispandbehavioralcontracts;

import java.util.Optional;

/**
 * A bounded first-in first-out buffer. The contract every implementation must keep:
 *
 * <ul>
 *   <li>Invariant: {@code 0 <= size() <= capacity()} and {@code capacity()} never changes.
 *   <li>{@code offer(e)}: null throws {@link NullPointerException} and changes nothing. If
 *       {@code size() < capacity()} the element is accepted, appended, and the result is true. If
 *       the buffer is full the result is false and the state is unchanged. Offers are valid after
 *       any earlier sequence of calls.
 *   <li>{@code poll()}: removes and returns the oldest accepted element, or empty if none. Every
 *       accepted element is returned exactly once, in acceptance order.
 * </ul>
 *
 * <p>Thread safety: none required; implementations are for single-threaded use.
 */
public interface Fifo<E> {
    boolean offer(E element);

    Optional<E> poll();

    int size();

    int capacity();
}
