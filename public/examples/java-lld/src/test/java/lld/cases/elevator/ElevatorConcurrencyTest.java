package lld.cases.elevator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.elevator.Request.CabinCall;
import lld.cases.elevator.Request.HallCall;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ElevatorConcurrencyTest {
    @RepeatedTest(50)
    void tenThreadsRacingForThreeInboxSlotsGetExactlyThreeAcceptances() throws Exception {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(10, 1, 3, 1));
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CyclicBarrier gate = new CyclicBarrier(10);
            List<Future<SubmitResult>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                int floor = i;
                futures.add(pool.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    return controller.submit(new CabinCall(0, floor));
                }));
            }
            int accepted = 0;
            int full = 0;
            for (Future<SubmitResult> future : futures) {
                SubmitResult result = future.get(20, TimeUnit.SECONDS);
                if (result instanceof SubmitResult.Accepted) {
                    accepted++;
                } else if (result.equals(new SubmitResult.Rejected(SubmitResult.Reason.QUEUE_FULL))) {
                    full++;
                }
            }

            assertEquals(3, accepted);
            assertEquals(7, full);
            assertEquals(3, controller.accepted());
            assertEquals(3, Simulation.runUntilQuiet(controller, 200).served().size());
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void producersOnFourThreadsAreAllServedByTheTickThread() throws Exception {
        int producers = 4;
        int each = 50;
        Set<Long> servedIds = ConcurrentHashMap.newKeySet();
        CountDownLatch allServed = new CountDownLatch(producers * each);
        Set<String> serverThreads = ConcurrentHashMap.newKeySet();
        ElevatorController controller = new ElevatorController(
                new ElevatorConfig(15, 3, 1_000, 1),
                new NearestCarDispatcher(),
                served -> {
                    servedIds.add(served.requestId());
                    serverThreads.add(Thread.currentThread().getName());
                    allServed.countDown();
                });
        ExecutorService pool = Executors.newFixedThreadPool(producers);
        AtomicInteger accepted = new AtomicInteger();
        try (ControllerLoop loop = ControllerLoop.start(controller, "elevator-tick")) {
            List<Future<?>> futures = new ArrayList<>();
            for (int p = 0; p < producers; p++) {
                int seed = p;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < each; i++) {
                        int floor = (seed * 7 + i * 3) % 15;
                        Request request = i % 2 == 0
                                ? new CabinCall(seed % 3, floor)
                                : new HallCall(Math.max(1, Math.min(13, floor)), i % 4 == 1 ? Direction.UP : Direction.DOWN);
                        if (controller.submit(request) instanceof SubmitResult.Accepted) {
                            accepted.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }

            assertEquals(producers * each, accepted.get());
            assertTrue(allServed.await(20, TimeUnit.SECONDS), "served " + servedIds.size());
            assertTrue(loop.stop(5_000));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(producers * each, servedIds.size());
        assertEquals(Set.of("elevator-tick"), serverThreads);
        assertEquals(producers * each, controller.snapshot().served());
        assertTrue(controller.snapshot().cars().stream().allMatch(car -> car.stops().isEmpty()));
    }

    @RepeatedTest(50)
    void anIdleLoopBlocksWithoutSpinningAndStopsOnInterrupt() throws Exception {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(5, 1, 10, 1));
        try (ControllerLoop loop = ControllerLoop.start(controller, "idle-tick")) {
            assertTrue(loop.stop(5_000));
        }

        assertEquals(0, controller.snapshot().tick());
    }
}
