package lld.m04.statemachinesandlegaltransitions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.Event;
import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.IllegalTransitionException;
import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.State;
import org.junit.jupiter.api.Test;

class JobStateMachineTest {

    /** The diagram, written independently of the implementation. */
    private static Map<State, Set<Event>> diagram() {
        Map<State, Set<Event>> edges = new EnumMap<>(State.class);
        edges.put(State.QUEUED, EnumSet.of(Event.START, Event.CANCEL));
        edges.put(State.RUNNING, EnumSet.of(Event.SUCCEED, Event.FAIL, Event.CANCEL));
        edges.put(State.FAILED, EnumSet.of(Event.RETRY));
        edges.put(State.SUCCEEDED, EnumSet.noneOf(Event.class));
        edges.put(State.CANCELLED, EnumSet.noneOf(Event.class));
        return edges;
    }

    private static TableDrivenJob jobIn(State target, int maxAttempts) {
        TableDrivenJob job = new TableDrivenJob(maxAttempts);
        switch (target) {
            case QUEUED -> { }
            case RUNNING -> job.fire(Event.START);
            case SUCCEEDED -> {
                job.fire(Event.START);
                job.fire(Event.SUCCEED);
            }
            case FAILED -> {
                job.fire(Event.START);
                job.fire(Event.FAIL);
            }
            case CANCELLED -> job.fire(Event.CANCEL);
        }
        return job;
    }

    @Test
    void everyStateEventPairMatchesTheDiagram() {
        Map<State, Set<Event>> diagram = diagram();
        for (State state : State.values()) {
            for (Event event : Event.values()) {
                TableDrivenJob job = jobIn(state, 3);
                if (diagram.get(state).contains(event)) {
                    job.fire(event);
                } else {
                    assertThrows(IllegalTransitionException.class, () -> job.fire(event),
                            state + " + " + event + " must be illegal");
                    assertEquals(state, job.state(), "illegal event must not move the job");
                }
            }
        }
    }

    @Test
    void tableDeclaresExactlyTheDiagramEdges() {
        TableDrivenJob job = new TableDrivenJob(1);
        for (State state : State.values()) {
            assertEquals(diagram().get(state), job.declaredEvents(state), "edges out of " + state);
        }
    }

    @Test
    void retryGuardStopsAfterMaxAttempts() {
        TableDrivenJob job = new TableDrivenJob(2);
        job.fire(Event.START);
        job.fire(Event.FAIL);
        job.fire(Event.RETRY);
        job.fire(Event.START);
        job.fire(Event.FAIL);

        IllegalTransitionException refused = assertThrows(IllegalTransitionException.class, () -> job.fire(Event.RETRY));
        assertEquals(State.FAILED, job.state());
        assertEquals(2, job.attempts());
        assertEquals(true, refused.getMessage().contains("attempts exhausted"));
    }

    @Test
    void terminalStatesAcceptNothing() {
        for (State terminal : new State[] {State.SUCCEEDED, State.CANCELLED}) {
            TableDrivenJob job = jobIn(terminal, 3);
            for (Event event : Event.values()) {
                assertThrows(IllegalTransitionException.class, () -> job.fire(event));
            }
        }
    }

    @Test
    void tableAndMethodStylesAgreeOnEveryEventSequenceUpToLengthSix() {
        Event[] events = Event.values();
        int sequences = 1;
        for (int i = 0; i < 6; i++) {
            sequences *= events.length;
        }
        for (int code = 0; code < sequences; code++) {
            TableDrivenJob table = new TableDrivenJob(2);
            MethodStyleJob methods = new MethodStyleJob(2);
            int rest = code;
            for (int step = 0; step < 6; step++) {
                Event event = events[rest % events.length];
                rest /= events.length;
                boolean tableRejected = rejects(() -> table.fire(event));
                boolean methodsRejected = rejects(() -> methods.fire(event));
                assertEquals(tableRejected, methodsRejected, "sequence " + code + " step " + step + " " + event);
                assertEquals(table.state(), methods.state());
                assertEquals(table.attempts(), methods.attempts());
            }
        }
    }

    private static boolean rejects(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalTransitionException expected) {
            return true;
        }
    }
}
