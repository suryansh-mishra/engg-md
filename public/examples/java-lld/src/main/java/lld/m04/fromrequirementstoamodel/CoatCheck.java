package lld.m04.fromrequirementstoamodel;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Coat-check model that satisfies the five requirements on the scope sheet.
 *
 * <p>Thread safety: none. A caller that shares an instance between threads must serialize
 * access; concurrency is a stated non-goal of this scope.
 */
public final class CoatCheck {

    /** A ticket is a value: the number is all that identifies the claim. */
    public record Ticket(int number) {
        public Ticket {
            if (number <= 0) {
                throw new IllegalArgumentException("ticket number must be positive: " + number);
            }
        }
    }

    /** A coat is described, not identified. Two identical descriptions are two different coats. */
    public record Coat(String description) {
        public Coat {
            Objects.requireNonNull(description, "description");
            if (description.isBlank()) {
                throw new IllegalArgumentException("coat description must not be blank");
            }
        }
    }

    public static final class NoFreeHookException extends IllegalStateException {
        public NoFreeHookException(int hooks) {
            super("all " + hooks + " hooks are occupied");
        }
    }

    public static final class UnknownTicketException extends IllegalArgumentException {
        public UnknownTicketException(Ticket ticket) {
            super("ticket " + ticket.number() + " is not active (never issued, or already used)");
        }
    }

    private final int hooks;
    private final Map<Ticket, Coat> hung = new HashMap<>();
    private int nextNumber = 1;

    public CoatCheck(int hooks) {
        if (hooks <= 0) {
            throw new IllegalArgumentException("hooks must be positive: " + hooks);
        }
        this.hooks = hooks;
    }

    /** R1, R2: issue a fresh ticket for the coat, or fail without changing any state. */
    public Ticket checkIn(Coat coat) {
        Objects.requireNonNull(coat, "coat");
        if (hung.size() == hooks) {
            throw new NoFreeHookException(hooks);
        }
        Ticket ticket = new Ticket(nextNumber++);
        hung.put(ticket, coat);
        return ticket;
    }

    /** R3, R4: return the coat for an active ticket and invalidate the ticket. */
    public Coat retrieve(Ticket ticket) {
        Objects.requireNonNull(ticket, "ticket");
        Coat coat = hung.remove(ticket);
        if (coat == null) {
            throw new UnknownTicketException(ticket);
        }
        return coat;
    }

    /** R5: how many hooks are in use. */
    public int occupiedHooks() {
        return hung.size();
    }
}
