package lld.cases.elevator;

/**
 * Owns the tick thread for real-time use. The thread blocks while nothing is pending and ticks
 * back to back while work remains; this class does not pace ticks, so a deployment would add a
 * clock-based delay between ticks. Stopping interrupts the thread and waits for it.
 */
public final class ControllerLoop implements AutoCloseable {
    private final Thread thread;

    private ControllerLoop(ElevatorController controller, String name) {
        this.thread = new Thread(() -> run(controller), name);
    }

    public static ControllerLoop start(ElevatorController controller, String name) {
        ControllerLoop loop = new ControllerLoop(controller, name);
        loop.thread.start();
        return loop;
    }

    private static void run(ElevatorController controller) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                controller.awaitWork();
                controller.tick();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Interrupts the tick thread and waits up to {@code millis} for it to finish. */
    public boolean stop(long millis) throws InterruptedException {
        thread.interrupt();
        thread.join(millis);
        return !thread.isAlive();
    }

    @Override
    public void close() {
        try {
            stop(5_000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
