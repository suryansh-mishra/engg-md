package lld.cases.scheduler;

/**
 * Lifecycle of a scheduled job. A periodic job alternates SCHEDULED and RUNNING until it is cancelled, fails, or the
 * scheduler shuts down. DONE, FAILED and CANCELLED are terminal.
 */
public enum JobState {
    SCHEDULED, RUNNING, DONE, FAILED, CANCELLED;

    public boolean isTerminal() {
        return this == DONE || this == FAILED || this == CANCELLED;
    }
}
