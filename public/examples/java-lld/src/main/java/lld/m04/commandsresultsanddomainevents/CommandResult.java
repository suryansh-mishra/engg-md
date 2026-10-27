package lld.m04.commandsresultsanddomainevents;

/**
 * Outcome of a command on {@link Reservation}. Expected business refusals are values, so a
 * caller must handle them; programming errors (null arguments) still throw.
 */
public sealed interface CommandResult {

    /** The command changed state; the new status is reported. */
    record Accepted(Reservation.Status status) implements CommandResult {
    }

    /** The command was refused and nothing changed. */
    record Rejected(Reason reason) implements CommandResult {
    }

    enum Reason {
        ALREADY_FINISHED,
        HOLD_EXPIRED,
        NOT_YET_DUE,
        NOT_HELD
    }
}
