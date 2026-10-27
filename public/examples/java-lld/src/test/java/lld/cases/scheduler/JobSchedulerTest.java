package lld.cases.scheduler;

import static java.util.concurrent.TimeUnit.HOURS;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import lld.cases.scheduler.demo.LostWakeupTimer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class JobSchedulerTest {
    private static final long HOUR = HOURS.toNanos(1);
    // Fake-clock tests use second-sized delays: a worker's real timed wait then cannot expire on its own mid-test.
    private static final long SEC = SECONDS.toNanos(1);

    private final FakeTicker ticker = new FakeTicker();
    private final BlockingQueue<Long> waits = new LinkedBlockingQueue<>();
    private final SchedulerObserver observer = new SchedulerObserver() {
        @Override
        public void onTimedWait(long delayNanos) {
            waits.add(delayNanos);
        }

        @Override
        public void onIdleWait() {
            waits.add(-1L);
        }
    };
    private final List<JobScheduler> created = new ArrayList<>();

    private JobScheduler scheduler(String name, int workers, int maxJobs) {
        JobScheduler scheduler = new JobScheduler(name, workers, maxJobs, ticker, observer);
        created.add(scheduler);
        return scheduler;
    }

    @AfterEach
    void closeSchedulers() {
        created.forEach(JobScheduler::close);
    }

    /** Blocks until a worker reports waiting for exactly {@code expected} (-1 = idle), discarding earlier events. */
    private void awaitWait(long expected) throws InterruptedException {
        while (true) {
            Long event = waits.poll(10, SECONDS);
            if (event == null) {
                throw new AssertionError("no worker started waiting for " + expected);
            }
            if (event == expected) {
                return;
            }
        }
    }

    /** With a single worker: every time it waits for a deadline, move the fake clock there and wake it. */
    private void driveUntil(JobScheduler scheduler, CountDownLatch done) throws InterruptedException {
        while (!done.await(0, NANOSECONDS)) {
            Long event = waits.poll(5, SECONDS);
            if (event != null && event > 0) {
                ticker.advance(event);
                scheduler.poke();
            }
        }
    }

    @Test
    void aDelayedJobRunsOnlyOnceItsDeadlineHasPassed() throws Exception {
        JobScheduler scheduler = scheduler("delayed", 1, 10);
        CountDownLatch ran = new CountDownLatch(1);
        ScheduledJob job = scheduler.schedule(ran::countDown, 1000, SECONDS);
        awaitWait(1000 * SEC);

        ticker.advance(999 * SEC);
        scheduler.poke();
        awaitWait(SEC);
        assertEquals(1, ran.getCount(), "one second early");
        assertEquals(JobState.SCHEDULED, job.state());

        ticker.advance(SEC);
        scheduler.poke();
        assertTrue(ran.await(10, SECONDS));
        awaitWait(-1);
        assertEquals(JobState.DONE, job.state());
        assertEquals(1, job.runCount());
        assertEquals(0, scheduler.liveJobs());
    }

    @Test
    void anEarlierJobInsertedWhileTheWorkerWaitsWakesItImmediately() throws Exception {
        JobScheduler scheduler = scheduler("earlier", 1, 10);
        CountDownLatch earlyRan = new CountDownLatch(1);
        ScheduledJob late = scheduler.schedule(() -> { }, 1, HOURS);
        awaitWait(HOUR);

        ScheduledJob early = scheduler.schedule(earlyRan::countDown, 10, SECONDS);
        awaitWait(10 * SEC);
        ticker.advance(10 * SEC);
        scheduler.poke();

        assertTrue(earlyRan.await(10, SECONDS));
        awaitWait(HOUR - 10 * SEC);
        assertEquals(JobState.SCHEDULED, late.state());
        assertEquals(JobState.DONE, early.state());
    }

    @Test
    void theLostWakeupTimerIgnoresAnEarlierJobUntilSomethingElseWakesIt() throws Exception {
        BlockingQueue<Long> timerWaits = new LinkedBlockingQueue<>();
        LostWakeupTimer timer = new LostWakeupTimer(ticker::nanos, timerWaits::add);
        timer.schedule(() -> { }, HOUR);
        while (timerWaits.poll(10, SECONDS) != HOUR) {
            // skip the initial idle wait
        }
        CountDownLatch ran = new CountDownLatch(1);

        timer.schedule(ran::countDown, 0);

        assertFalse(ran.await(300, MILLISECONDS), "a job due now is stuck behind a deadline an hour away");
        timer.nudge();
        assertTrue(ran.await(10, SECONDS), "it only runs once something wakes the timer");
    }

    @Test
    void jobsRunInDueOrderThenSubmissionOrderEvenAcrossTickerWraparound() throws Exception {
        FakeTicker nearOverflow = new FakeTicker(Long.MAX_VALUE - 5);
        JobScheduler scheduler = new JobScheduler("wrap", 1, 10, nearOverflow, observer);
        created.add(scheduler);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(3);
        scheduler.schedule(() -> { order.add("late"); done.countDown(); }, 10, NANOSECONDS);
        scheduler.schedule(() -> { order.add("first"); done.countDown(); }, 5, NANOSECONDS);
        scheduler.schedule(() -> { order.add("second"); done.countDown(); }, 5, NANOSECONDS);
        awaitWait(5);

        nearOverflow.advance(20);
        scheduler.poke();

        assertTrue(done.await(10, SECONDS));
        assertEquals(List.of("first", "second", "late"), order);
        assertTrue(nearOverflow.nanos() < 0, "the tick counter wrapped");
    }

    @Test
    void cancellingAScheduledJobPreventsItAndRefreshesTheWorkersWait() throws Exception {
        JobScheduler scheduler = scheduler("cancel", 1, 10);
        ScheduledJob job = scheduler.schedule(() -> { throw new AssertionError("must not run"); }, 1, HOURS);
        awaitWait(HOUR);

        assertTrue(job.cancel());

        awaitWait(-1);
        assertEquals(JobState.CANCELLED, job.state());
        assertFalse(job.cancel(), "already cancelled");
        assertEquals(0, scheduler.liveJobs());
        assertEquals(0, job.runCount());
    }

    @Test
    void aRunningOneShotCannotBeCancelledButARunningPeriodicJobStopsAfterItsCurrentRun() throws Exception {
        JobScheduler scheduler = scheduler("running", 2, 10);
        CountDownLatch oneShotRunning = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScheduledJob oneShot = scheduler.schedule(() -> {
            oneShotRunning.countDown();
            await(release);
        }, 0, NANOSECONDS);
        assertTrue(oneShotRunning.await(10, SECONDS));
        assertEquals(JobState.RUNNING, oneShot.state());
        assertFalse(oneShot.cancel());

        CountDownLatch periodicRunning = new CountDownLatch(1);
        AtomicInteger periodicRuns = new AtomicInteger();
        ScheduledJob periodic = scheduler.scheduleAtFixedRate(() -> {
            periodicRuns.incrementAndGet();
            periodicRunning.countDown();
            await(release);
        }, 0, 1, NANOSECONDS);
        assertTrue(periodicRunning.await(10, SECONDS));
        assertTrue(periodic.cancel());
        assertFalse(periodic.cancel(), "second request changes nothing");

        release.countDown();
        scheduler.shutdown();
        assertTrue(scheduler.awaitTermination(10, SECONDS));
        assertEquals(JobState.DONE, oneShot.state());
        assertEquals(JobState.CANCELLED, periodic.state());
        assertEquals(1, periodicRuns.get(), "cancelled during run 1: no run 2");
    }

    @Test
    void fixedRateCatchesUpAfterALongRunWhileFixedDelayRestartsTheGap() throws Exception {
        assertEquals(List.of(0L, 25 * SEC, 50 * SEC, 75 * SEC), startTicks(true));
        assertEquals(List.of(0L, 35 * SEC, 70 * SEC, 105 * SEC), startTicks(false));
    }

    private List<Long> startTicks(boolean fixedRate) throws InterruptedException {
        FakeTicker local = new FakeTicker();
        BlockingQueue<Long> localWaits = new LinkedBlockingQueue<>();
        SchedulerObserver localObserver = new SchedulerObserver() {
            @Override
            public void onTimedWait(long delayNanos) {
                localWaits.add(delayNanos);
            }
        };
        JobScheduler scheduler = new JobScheduler("rate", 1, 5, local, localObserver);
        created.add(scheduler);
        List<Long> starts = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch four = new CountDownLatch(4);
        Runnable twentyFiveSecondTask = () -> {
            starts.add(local.nanos());
            local.advance(25 * SEC);
            four.countDown();
        };
        ScheduledJob job = fixedRate
                ? scheduler.scheduleAtFixedRate(twentyFiveSecondTask, 0, 10, SECONDS)
                : scheduler.scheduleWithFixedDelay(twentyFiveSecondTask, 0, 10, SECONDS);
        while (!four.await(0, NANOSECONDS)) {
            Long delay = localWaits.poll(5, SECONDS);
            if (delay != null) {
                local.advance(delay);
                scheduler.poke();
            }
        }
        job.cancel();
        synchronized (starts) {
            return new ArrayList<>(starts.subList(0, 4));
        }
    }

    @RepeatedTest(50)
    void everyTriggerRunsExactlyOnceEvenWithManyWorkers() throws Exception {
        int jobs = 40;
        JobScheduler scheduler = new JobScheduler("once", 4, jobs, ticker, SchedulerObserver.NONE);
        AtomicIntegerArray runs = new AtomicIntegerArray(jobs);
        CountDownLatch all = new CountDownLatch(jobs);
        try {
            for (int i = 0; i < jobs; i++) {
                int index = i;
                scheduler.schedule(() -> {
                    runs.incrementAndGet(index);
                    all.countDown();
                }, 0, NANOSECONDS);
            }
            assertTrue(all.await(20, SECONDS));
        } finally {
            scheduler.close();
        }
        for (int i = 0; i < jobs; i++) {
            assertEquals(1, runs.get(i), "job " + i);
        }
    }

    @RepeatedTest(50)
    void aPeriodicJobNeverOverlapsItselfAcrossWorkers() throws Exception {
        JobScheduler scheduler = new JobScheduler("overlap", 4, 5, ticker, observer);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch enough = new CountDownLatch(30);
        try {
            scheduler.scheduleAtFixedRate(() -> {
                maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
                runs.incrementAndGet();
                active.decrementAndGet();
                enough.countDown();
            }, 0, 1, NANOSECONDS);
            while (!enough.await(0, NANOSECONDS)) {
                Long delay = waits.poll(5, SECONDS);
                if (delay != null && delay > 0) {
                    ticker.advance(delay);
                    scheduler.poke();
                }
            }
        } finally {
            scheduler.close();
        }
        assertEquals(1, maxActive.get());
        assertTrue(runs.get() >= 30);
    }

    @Test
    void shutdownCancelsPendingJobsRejectsNewOnesAndLetsRunningWorkFinish() throws Exception {
        JobScheduler scheduler = scheduler("shutdown", 2, 10);
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScheduledJob runningJob = scheduler.schedule(() -> {
            running.countDown();
            await(release);
        }, 0, NANOSECONDS);
        ScheduledJob pending = scheduler.schedule(() -> { throw new AssertionError("must not run"); }, 1, HOURS);
        ScheduledJob periodic = scheduler.scheduleWithFixedDelay(() -> { throw new AssertionError("no"); }, 1, 1, HOURS);
        assertTrue(running.await(10, SECONDS));

        scheduler.shutdown();

        assertEquals(JobState.CANCELLED, pending.state());
        assertEquals(JobState.CANCELLED, periodic.state());
        assertEquals(1, scheduler.liveJobs());
        assertThrows(RejectedExecutionException.class, () -> scheduler.schedule(() -> { }, 0, NANOSECONDS));
        assertFalse(scheduler.awaitTermination(0, NANOSECONDS), "the running task has not finished yet");
        release.countDown();
        assertTrue(scheduler.awaitTermination(10, SECONDS));
        assertEquals(JobState.DONE, runningJob.state());
        assertEquals(0, scheduler.liveJobs());
    }

    @Test
    void aPeriodicJobRunningAtShutdownIsNotRescheduled() throws Exception {
        JobScheduler scheduler = scheduler("periodic-shutdown", 1, 10);
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        ScheduledJob periodic = scheduler.scheduleAtFixedRate(() -> {
            runs.incrementAndGet();
            running.countDown();
            await(release);
        }, 0, 1, NANOSECONDS);
        assertTrue(running.await(10, SECONDS));

        scheduler.shutdown();
        release.countDown();

        assertTrue(scheduler.awaitTermination(10, SECONDS));
        assertEquals(JobState.CANCELLED, periodic.state());
        assertEquals(1, runs.get());
    }

    @Test
    void shutdownNowInterruptsABlockedTask() throws Exception {
        JobScheduler scheduler = scheduler("interrupt", 1, 10);
        CountDownLatch running = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        scheduler.schedule(() -> {
            running.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        }, 0, NANOSECONDS);
        assertTrue(running.await(10, SECONDS));

        scheduler.shutdownNow();

        assertTrue(scheduler.awaitTermination(10, SECONDS));
        assertTrue(interrupted.get());
    }

    @Test
    void theNumberOfLiveJobsIsBounded() throws Exception {
        JobScheduler scheduler = scheduler("bound", 1, 2);
        ScheduledJob first = scheduler.schedule(() -> { }, 1, HOURS);
        scheduler.schedule(() -> { }, 1, HOURS);

        assertThrows(RejectedExecutionException.class, () -> scheduler.schedule(() -> { }, 1, HOURS));
        assertEquals(2, scheduler.liveJobs());

        assertTrue(first.cancel());
        scheduler.schedule(() -> { }, 1, HOURS);
        assertEquals(2, scheduler.liveJobs());
    }

    @Test
    void aFailingTaskIsRecordedStopsItsPeriodicJobAndDoesNotKillTheWorker() throws Exception {
        JobScheduler scheduler = scheduler("failure", 1, 10);
        IllegalStateException boom = new IllegalStateException("boom");
        ScheduledJob oneShot = scheduler.schedule(() -> { throw boom; }, 0, NANOSECONDS);
        ScheduledJob periodic = scheduler.scheduleAtFixedRate(() -> { throw boom; }, 0, 1, NANOSECONDS);
        CountDownLatch survivor = new CountDownLatch(1);
        scheduler.schedule(survivor::countDown, 0, NANOSECONDS);

        assertTrue(survivor.await(10, SECONDS));
        awaitWait(-1);

        assertEquals(JobState.FAILED, oneShot.state());
        assertSame(boom, oneShot.failure().orElseThrow());
        assertEquals(JobState.FAILED, periodic.state());
        assertEquals(1, periodic.runCount(), "a failed periodic job is not run again");
        assertEquals(0, scheduler.liveJobs());
    }

    @Test
    void threadCountStaysAtTheConfiguredNumberOfWorkers() throws Exception {
        JobScheduler scheduler = new JobScheduler("bounded-threads", 3, 100, ticker, SchedulerObserver.NONE);
        created.add(scheduler);
        CountDownLatch all = new CountDownLatch(100);
        for (int i = 0; i < 100; i++) {
            scheduler.schedule(all::countDown, 0, NANOSECONDS);
        }
        assertTrue(all.await(20, SECONDS));

        long workers = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("job-scheduler-bounded-threads-"))
                .count();
        assertEquals(3, workers);
    }

    @Test
    void invalidArgumentsAreRejected() {
        JobScheduler scheduler = scheduler("validate", 1, 2);
        assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(() -> { }, -1, NANOSECONDS));
        assertThrows(IllegalArgumentException.class,
                () -> scheduler.schedule(() -> { }, JobScheduler.MAX_DELAY_NANOS + 1, NANOSECONDS));
        assertThrows(IllegalArgumentException.class, () -> scheduler.scheduleAtFixedRate(() -> { }, 0, 0, NANOSECONDS));
        assertThrows(IllegalArgumentException.class, () -> scheduler.scheduleWithFixedDelay(() -> { }, 0, -5, NANOSECONDS));
        assertThrows(NullPointerException.class, () -> scheduler.schedule(null, 0, NANOSECONDS));
        assertThrows(IllegalArgumentException.class, () -> JobScheduler.create("x", 0, 1));
        assertEquals(0, scheduler.liveJobs());
    }

    @Test
    void realClockSmokeTestRunsADelayedJobOnTheSystemTicker() throws Exception {
        try (JobScheduler real = JobScheduler.create("real", 2, 10)) {
            CountDownLatch ran = new CountDownLatch(1);
            long start = System.nanoTime();
            real.schedule(ran::countDown, 20, MILLISECONDS);
            assertTrue(ran.await(10, SECONDS));
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(20), "not run before its delay");
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
