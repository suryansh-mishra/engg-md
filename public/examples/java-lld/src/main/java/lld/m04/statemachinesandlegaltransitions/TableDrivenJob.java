package lld.m04.statemachinesandlegaltransitions;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * A background job whose lifecycle is a table of (state, event) to next state, with one guard.
 *
 * <p>Legal transitions:
 * <pre>
 * QUEUED    --START-->  RUNNING
 * QUEUED    --CANCEL--> CANCELLED
 * RUNNING   --SUCCEED-> SUCCEEDED
 * RUNNING   --FAIL-->   FAILED
 * RUNNING   --CANCEL--> CANCELLED
 * FAILED    --RETRY-->  QUEUED     [guard: attempts &lt; maxAttempts]
 * </pre>
 * SUCCEEDED and CANCELLED are terminal. FAILED is terminal once attempts are exhausted.
 *
 * <p>Thread safety: not thread-safe; {@link #fire} is a read-modify-write of two fields.
 */
public final class TableDrivenJob {

    public enum State { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    public enum Event { START, SUCCEED, FAIL, CANCEL, RETRY }

    public static final class IllegalTransitionException extends IllegalStateException {
        public IllegalTransitionException(State state, Event event, String why) {
            super("cannot " + event + " while " + state + ": " + why);
        }
    }

    private record Transition(State to, IntPredicate guard, String guardDescription) {
        static Transition always(State to) {
            return new Transition(to, attempts -> true, "");
        }
    }

    private final Map<State, Map<Event, Transition>> table = new EnumMap<>(State.class);
    private final int maxAttempts;
    private State state = State.QUEUED;
    private int attempts;

    public TableDrivenJob(int maxAttempts) {
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("maxAttempts must be positive: " + maxAttempts);
        }
        this.maxAttempts = maxAttempts;
        for (State s : State.values()) {
            table.put(s, new EnumMap<>(Event.class));
        }
        table.get(State.QUEUED).put(Event.START, Transition.always(State.RUNNING));
        table.get(State.QUEUED).put(Event.CANCEL, Transition.always(State.CANCELLED));
        table.get(State.RUNNING).put(Event.SUCCEED, Transition.always(State.SUCCEEDED));
        table.get(State.RUNNING).put(Event.FAIL, Transition.always(State.FAILED));
        table.get(State.RUNNING).put(Event.CANCEL, Transition.always(State.CANCELLED));
        table.get(State.FAILED).put(Event.RETRY,
                new Transition(State.QUEUED, used -> used < maxAttempts, "attempts exhausted"));
    }

    public State state() {
        return state;
    }

    public int attempts() {
        return attempts;
    }

    /** Apply the event or throw without changing state. */
    public void fire(Event event) {
        Objects.requireNonNull(event, "event");
        Transition transition = table.get(state).get(event);
        if (transition == null) {
            throw new IllegalTransitionException(state, event, "no such transition");
        }
        if (!transition.guard().test(attempts)) {
            throw new IllegalTransitionException(state, event, transition.guardDescription());
        }
        if (event == Event.START) {
            attempts++;
        }
        state = transition.to();
    }

    /** Events that have an edge out of the given state, ignoring guards; used to check a diagram against the table. */
    public Set<Event> declaredEvents(State from) {
        return Set.copyOf(table.get(from).keySet());
    }

    public int maxAttempts() {
        return maxAttempts;
    }
}
