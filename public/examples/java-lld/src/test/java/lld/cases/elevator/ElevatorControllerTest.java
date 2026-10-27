package lld.cases.elevator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.elevator.Request.CabinCall;
import lld.cases.elevator.Request.HallCall;
import lld.cases.elevator.Snapshot.CarSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ElevatorControllerTest {
    private static ElevatorConfig config(int floors, int cars) {
        return new ElevatorConfig(floors, cars, 1_000, 2);
    }

    /** Doors-open implies stopped, and the doors are seen closed (IDLE) before any movement. */
    static void assertSafeStep(Snapshot before, Snapshot after, int floors) {
        for (int i = 0; i < after.cars().size(); i++) {
            CarSnapshot was = before.cars().get(i);
            CarSnapshot now = after.cars().get(i);
            String context = "car " + i + " tick " + after.tick() + ": " + was + " -> " + now;
            assertTrue(now.floor() >= 0 && now.floor() < floors, context);
            if (was.mode() == CarMode.DOORS_OPEN) {
                assertEquals(was.floor(), now.floor(), "moved with doors open: " + context);
                assertTrue(now.mode() != CarMode.MOVING, "left with doors open: " + context);
            }
            if (now.mode() == CarMode.DOORS_OPEN) {
                assertTrue(now.doorTicksLeft() > 0, context);
            }
            assertTrue(Math.abs(now.floor() - was.floor()) <= 1, "teleported: " + context);
        }
    }

    @Test
    void aSingleCabinCallProducesAnExactTrace() {
        ElevatorController controller = new ElevatorController(config(10, 1));
        assertEquals(new SubmitResult.Accepted(1), controller.submit(new CabinCall(0, 3)));

        List<String> trace = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            TickReport report = controller.tick();
            CarSnapshot car = controller.snapshot().cars().get(0);
            trace.add(report.tick() + ":" + car.floor() + ":" + car.mode() + ":" + car.doorTicksLeft() + ":" + report.served().size());
        }

        assertEquals(
                List.of(
                        "1:1:MOVING:0:0",
                        "2:2:MOVING:0:0",
                        "3:3:DOORS_OPEN:2:1",
                        "4:3:DOORS_OPEN:1:0",
                        "5:3:IDLE:0:0",
                        "6:3:IDLE:0:0",
                        "7:3:IDLE:0:0"),
                trace);
    }

    @Test
    void aHallCallAtTheIdleCarsFloorOpensTheDoorsOnTheFirstTick() {
        ElevatorController controller = new ElevatorController(config(5, 1));
        controller.submit(new HallCall(0, Direction.UP));

        TickReport report = controller.tick();

        assertEquals(List.of(new TickReport.Served(1, 0, 0, 1)), report.served());
        assertEquals(CarMode.DOORS_OPEN, controller.snapshot().cars().get(0).mode());
    }

    @Test
    void theCarServesStopsInSweepOrderAndSkipsOppositeDirectionCallsUntilItTurns() {
        ElevatorController controller = new ElevatorController(config(10, 1));
        controller.submit(new CabinCall(0, 5));
        controller.submit(new CabinCall(0, 2));
        controller.submit(new HallCall(4, Direction.DOWN));
        controller.submit(new HallCall(3, Direction.UP));

        Simulation.Result result = Simulation.runUntilQuiet(controller, 100);

        assertTrue(result.quiet());
        List<String> order = result.served().stream().map(s -> s.requestId() + "@" + s.floor() + "t" + s.tick()).toList();
        // ids: 1=cabin5 2=cabin2 3=hall4 down 4=hall3 up. Up sweep: 2, 3, 5; down sweep: 4. Each stop adds 2 dwell ticks and 1 closed-door tick.
        assertEquals(List.of("2@2t2", "4@3t5", "1@5t9", "3@4t12"), order);
    }

    @Test
    void aRequestForTheFloorWhereDoorsAreOpenIsServedAtOnceWithoutExtendingTheDwell() {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(5, 1, 100, 3));
        controller.submit(new CabinCall(0, 1));
        controller.tick();
        assertEquals(CarMode.DOORS_OPEN, controller.snapshot().cars().get(0).mode());
        int leftBefore = controller.snapshot().cars().get(0).doorTicksLeft();

        controller.submit(new CabinCall(0, 1));
        TickReport report = controller.tick();

        assertEquals(1, report.served().size());
        assertEquals(leftBefore - 1, controller.snapshot().cars().get(0).doorTicksLeft());
    }

    @Test
    void passengersPressingTheCurrentFloorCannotHoldTheDoorsOpenForever() {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(6, 1, 100, 3));
        controller.submit(new CabinCall(0, 1));
        controller.tick();
        controller.submit(new CabinCall(0, 4));
        int ticksWithDoorsOpen = 1;
        for (int i = 0; i < 30 && controller.snapshot().cars().get(0).mode() == CarMode.DOORS_OPEN; i++) {
            controller.submit(new CabinCall(0, 1));
            controller.tick();
            if (controller.snapshot().cars().get(0).mode() == CarMode.DOORS_OPEN) {
                ticksWithDoorsOpen++;
            }
        }

        assertEquals(3, ticksWithDoorsOpen);
        assertTrue(Simulation.runUntilQuiet(controller, 50).quiet());
        assertEquals(4, controller.snapshot().cars().get(0).floor());
    }

    @Test
    void submitRejectsBadRequestsWithoutQueueingThem() {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(4, 2, 2, 2));

        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.INVALID_FLOOR), controller.submit(new CabinCall(0, 4)));
        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.INVALID_FLOOR), controller.submit(new HallCall(-1, Direction.UP)));
        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.INVALID_DIRECTION), controller.submit(new HallCall(3, Direction.UP)));
        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.INVALID_DIRECTION), controller.submit(new HallCall(0, Direction.DOWN)));
        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.UNKNOWN_CAR), controller.submit(new CabinCall(2, 1)));
        assertEquals(0, controller.accepted());
        assertFalse(controller.busy());
    }

    @Test
    void aFullInboxRejectsAndTheRejectedRequestIsNeverServed() {
        ElevatorController controller = new ElevatorController(new ElevatorConfig(8, 1, 2, 1));
        assertTrue(controller.submit(new CabinCall(0, 1)) instanceof SubmitResult.Accepted);
        assertTrue(controller.submit(new CabinCall(0, 2)) instanceof SubmitResult.Accepted);
        assertEquals(new SubmitResult.Rejected(SubmitResult.Reason.QUEUE_FULL), controller.submit(new CabinCall(0, 7)));
        assertEquals(2, controller.accepted());

        int servedFirstTick = controller.tick().served().size();
        assertTrue(controller.submit(new CabinCall(0, 3)) instanceof SubmitResult.Accepted);
        Simulation.Result result = Simulation.runUntilQuiet(controller, 100);

        assertEquals(3, servedFirstTick + result.served().size());
        assertTrue(result.served().stream().noneMatch(s -> s.floor() == 7));
        assertEquals(3, controller.accepted());
    }

    @Test
    void nearestCarCostWeighsDistanceStopsAndTravellingAway() {
        Dispatcher dispatcher = new NearestCarDispatcher();
        HallCall call = new HallCall(8, Direction.DOWN);
        List<CarView> twoIdle = List.of(
                new CarView(0, 2, CarMode.IDLE, Direction.UP, 0), new CarView(1, 9, CarMode.IDLE, Direction.UP, 0));
        assertEquals(1, dispatcher.choose(call, twoIdle));

        List<CarView> tie = List.of(
                new CarView(0, 5, CarMode.IDLE, Direction.UP, 0), new CarView(1, 11, CarMode.IDLE, Direction.UP, 0));
        assertEquals(0, dispatcher.choose(call, tie));

        List<CarView> awayVersusFarther = List.of(
                new CarView(0, 5, CarMode.MOVING, Direction.UP, 0), new CarView(1, 8, CarMode.IDLE, Direction.UP, 0));
        assertEquals(1, dispatcher.choose(new HallCall(3, Direction.UP), awayVersusFarther));

        List<CarView> busyNear = List.of(
                new CarView(0, 4, CarMode.IDLE, Direction.UP, 4), new CarView(1, 8, CarMode.IDLE, Direction.UP, 0));
        assertEquals(1, dispatcher.choose(new HallCall(5, Direction.UP), busyNear));
    }

    @Test
    void identicalScriptsGiveIdenticalOutcomes() {
        assertEquals(runScript(77L), runScript(77L));
        assertFalse(runScript(77L).equals(runScript(78L)));
    }

    private static List<String> runScript(long seed) {
        ElevatorConfig config = config(12, 3);
        ElevatorController controller = new ElevatorController(config);
        Random random = new Random(seed);
        List<String> log = new ArrayList<>();
        for (int tick = 0; tick < 150; tick++) {
            if (tick < 100 && random.nextInt(3) == 0) {
                controller.submit(randomRequest(random, config));
            }
            TickReport report = controller.tick();
            report.served().forEach(s -> log.add(s.toString()));
            log.add(controller.snapshot().cars().toString());
        }
        return log;
    }

    private static Request randomRequest(Random random, ElevatorConfig config) {
        if (random.nextBoolean()) {
            return new CabinCall(random.nextInt(config.cars()), random.nextInt(config.floors()));
        }
        int floor = random.nextInt(config.floors());
        Direction direction = random.nextBoolean() ? Direction.UP : Direction.DOWN;
        if (floor == 0) {
            direction = Direction.UP;
        } else if (floor == config.floors() - 1) {
            direction = Direction.DOWN;
        }
        return new HallCall(floor, direction);
    }

    @Test
    void everyAcceptedRequestIsServedWithinTheWorstCaseBoundAndNoCarEverBreaksSafety() {
        ElevatorConfig config = config(12, 3);
        long bound = ElevatorController.worstCaseTicks(config);
        long worstSeen = 0;
        for (long seed = 1; seed <= 40; seed++) {
            ElevatorController controller = new ElevatorController(config);
            Random random = new Random(seed);
            Map<Long, Long> submittedAt = new HashMap<>();
            long accepted = 0;
            long served = 0;
            Snapshot previous = controller.snapshot();
            for (long tick = 0; tick < 2_000; tick++) {
                if (tick < 400) {
                    for (int n = random.nextInt(3); n > 0; n--) {
                        if (controller.submit(randomRequest(random, config)) instanceof SubmitResult.Accepted ok) {
                            submittedAt.put(ok.id(), tick);
                            accepted++;
                        }
                    }
                } else if (!controller.busy()) {
                    break;
                }
                TickReport report = controller.tick();
                for (TickReport.Served s : report.served()) {
                    served++;
                    long wait = s.tick() - submittedAt.get(s.requestId());
                    worstSeen = Math.max(worstSeen, wait);
                    assertTrue(wait <= bound, "seed " + seed + " request " + s + " waited " + wait + " > " + bound);
                }
                assertSafeStep(previous, controller.snapshot(), config.floors());
                previous = controller.snapshot();
            }
            assertFalse(controller.busy(), "seed " + seed + " did not quiesce");
            assertEquals(accepted, served, "seed " + seed);
            assertEquals(accepted, controller.accepted());
            assertEquals(0, controller.pending());
        }
        assertTrue(worstSeen > 0);
    }

    @Test
    void tickBelongsToOneOwnerThread() throws Exception {
        ElevatorController controller = new ElevatorController(config(5, 1));
        controller.tick();

        AtomicInteger failures = new AtomicInteger();
        Thread other = new Thread(() -> {
            try {
                controller.tick();
            } catch (IllegalStateException expected) {
                failures.incrementAndGet();
            }
        }, "intruder");
        other.start();
        other.join(5_000);

        assertEquals(1, failures.get());
        assertEquals(1, controller.snapshot().tick());
    }

    @Test
    void aFailingDispatcherLeavesTheRequestQueuedForTheNextTick() {
        AtomicInteger calls = new AtomicInteger();
        Dispatcher flaky = (call, cars) -> {
            if (calls.getAndIncrement() == 0) {
                throw new IllegalStateException("boom");
            }
            return 0;
        };
        ElevatorController controller = new ElevatorController(config(6, 1), flaky, served -> {
        });
        controller.submit(new HallCall(3, Direction.UP));

        assertThrows(IllegalStateException.class, controller::tick);
        assertEquals(1, controller.pending());

        assertTrue(Simulation.runUntilQuiet(controller, 50).quiet());
        assertEquals(0, controller.pending());
        assertEquals(1, controller.snapshot().served());
    }

    @Test
    void aDispatcherReturningANonexistentCarIsRejected() {
        ElevatorController controller = new ElevatorController(config(6, 2), (call, cars) -> 5, served -> {
        });
        controller.submit(new HallCall(3, Direction.UP));

        assertThrows(IllegalStateException.class, controller::tick);
        assertEquals(1, controller.pending());
    }

    @Test
    void simulationReportsWhenItRanOutOfTicks() {
        ElevatorController controller = new ElevatorController(config(30, 1));
        controller.submit(new CabinCall(0, 29));

        Simulation.Result result = Simulation.runUntilQuiet(controller, 5);

        assertFalse(result.quiet());
        assertEquals(5, result.ticksRun());
        assertThrows(IllegalArgumentException.class, () -> Simulation.runUntilQuiet(controller, -1));
    }

    @Test
    void configurationRejectsNonsense() {
        assertThrows(IllegalArgumentException.class, () -> new ElevatorConfig(1, 1, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> new ElevatorConfig(10, 0, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> new ElevatorConfig(10, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ElevatorConfig(10, 1, 10, 0));
    }
}
