package lld.m04.statemachinesandlegaltransitions;

import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.Event;
import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.IllegalTransitionException;
import lld.m04.statemachinesandlegaltransitions.TableDrivenJob.State;

/**
 * The same lifecycle written as one method per event. Short and readable for five states; the
 * point of keeping it is the equivalence test, and to show where each style scatters its rules.
 *
 * <p>Thread safety: not thread-safe.
 */
public final class MethodStyleJob {

    private final int maxAttempts;
    private State state = State.QUEUED;
    private int attempts;

    public MethodStyleJob(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public State state() {
        return state;
    }

    public int attempts() {
        return attempts;
    }

    public void start() {
        require(state == State.QUEUED, Event.START);
        attempts++;
        state = State.RUNNING;
    }

    public void succeed() {
        require(state == State.RUNNING, Event.SUCCEED);
        state = State.SUCCEEDED;
    }

    public void fail() {
        require(state == State.RUNNING, Event.FAIL);
        state = State.FAILED;
    }

    public void cancel() {
        require(state == State.QUEUED || state == State.RUNNING, Event.CANCEL);
        state = State.CANCELLED;
    }

    public void retry() {
        require(state == State.FAILED && attempts < maxAttempts, Event.RETRY);
        state = State.QUEUED;
    }

    private void require(boolean legal, Event event) {
        if (!legal) {
            throw new IllegalTransitionException(state, event, "not allowed");
        }
    }

    public void fire(Event event) {
        switch (event) {
            case START -> start();
            case SUCCEED -> succeed();
            case FAIL -> fail();
            case CANCEL -> cancel();
            case RETRY -> retry();
        }
    }
}
