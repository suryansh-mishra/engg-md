package lld.m08.deadlocklivelockstarvationandcontention.demo;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Manual demo, not a test: reproduces the {@link CyclicLocking} deadlock, prints what the JVM
 * reports about it (the same fields a thread dump shows), then breaks the cycle by interrupting.
 *
 * <p>Run: {@code java -cp <classes> lld.m08.deadlocklivelockstarvationandcontention.demo.DeadlockReport}.
 * Every wait is bounded; the process exits with status 1 if no deadlock is reported in 10 seconds.
 */
public final class DeadlockReport {
    private DeadlockReport() {}

    public static void main(String[] args) throws Exception {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        CyclicBarrier bothHoldFirst = new CyclicBarrier(2);
        CyclicLocking locking = new CyclicLocking(() -> {
            try {
                bothHoldFirst.await(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread t1 = new Thread(() -> run(locking::aThenB), "cycle-1");
        Thread t2 = new Thread(() -> run(locking::bThenA), "cycle-2");
        t1.start();
        t2.start();
        int status = 1;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            long[] ids = null;
            while (ids == null && System.nanoTime() < deadline) {
                ids = mx.findDeadlockedThreads();
                if (ids == null) {
                    LockSupport.parkNanos(1_000_000L);
                }
            }
            if (ids != null) {
                ThreadInfo[] infos = mx.getThreadInfo(ids, true, true);
                Arrays.sort(infos, Comparator.comparing(ThreadInfo::getThreadName));
                for (ThreadInfo info : infos) {
                    System.out.println(info.getThreadName() + " state=" + info.getThreadState());
                    System.out.println("  waiting for " + shorten(info.getLockName()));
                    System.out.println("  which is held by " + info.getLockOwnerName());
                    for (var lock : info.getLockedSynchronizers()) {
                        System.out.println("  owns " + shorten(lock.toString()));
                    }
                    StackTraceElement[] stack = info.getStackTrace();
                    for (int i = 0; i < Math.min(stack.length, 8); i++) {
                        System.out.println("    at " + stack[i]);
                    }
                }
                status = 0;
            } else {
                System.out.println("no deadlock reported within 10 seconds");
            }
        } finally {
            t1.interrupt();
            t2.interrupt();
            t1.join(5_000);
            t2.join(5_000);
            System.out.println("after interrupt: alive=" + (t1.isAlive() || t2.isAlive())
                    + ", anyLockHeld=" + locking.anyLockHeld());
        }
        System.exit(status);
    }

    private static String shorten(String s) {
        return s == null ? "null" : s.replaceAll("@[0-9a-f]+", "@<id>");
    }

    private interface Task {
        void run() throws InterruptedException;
    }

    private static void run(Task task) {
        try {
            task.run();
        } catch (InterruptedException e) {
            System.out.println(Thread.currentThread().getName() + " interrupted, released its first lock");
        }
    }
}
