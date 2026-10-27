package lld.m06.publicapisurfaceandminimalinterfaces;

import java.util.Optional;

/**
 * Seat holds for one event. This interface is the whole public contract: four methods.
 *
 * <p>Contract, stated once for every implementation:
 * <ul>
 *   <li>Every argument must be non-null ({@link NullPointerException} otherwise) and non-blank
 *       ({@link IllegalArgumentException} otherwise).</li>
 *   <li>{@link #hold} on a seat that does not exist throws {@link IllegalArgumentException}; on a seat that
 *       is already held or confirmed it throws {@link SeatTakenException}. A failed call changes nothing.</li>
 *   <li>{@link #confirm} is legal only for a hold in state {@link HoldState#HELD}; any other state throws
 *       {@link IllegalStateException}. An unknown hold id throws {@link IllegalArgumentException}.</li>
 *   <li>{@link #release} frees a held seat. Releasing an already released hold is a no-op; releasing a
 *       confirmed hold throws {@link IllegalStateException}.</li>
 *   <li>{@link #find} returns an empty Optional for an unknown id, because absence is an ordinary answer.</li>
 * </ul>
 * Implementations must be safe to call from several threads. {@link Hold} values are immutable snapshots.
 */
public interface SeatDesk {

    Hold hold(String seatId, String customerId);

    Hold confirm(String holdId);

    void release(String holdId);

    Optional<Hold> find(String holdId);
}
