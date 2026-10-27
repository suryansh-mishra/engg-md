package lld.cases.elevator;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Deterministic tick-driven controller for a bank of cars.
 *
 * <p>Thread safety: {@link #submit}, {@link #snapshot} and {@link #accepted} may be called from any
 * thread. {@link #tick} and {@link #awaitWork} belong to one owner thread, claimed by the first call;
 * a second thread calling them gets {@link IllegalStateException}. All car state is confined to that
 * owner thread and is published to other threads only as an immutable {@link Snapshot}.
 *
 * <p>Progress: an accepted request is dispatched to one car on the next tick and stays assigned to
 * that car until it is served. A car sweeps floor to floor in its heading until nothing lies ahead,
 * then reverses, so a request waits at most about two sweeps plus the dwell of every stop; see
 * {@link #worstCaseTicks}.
 */
public final class ElevatorController {
    private record Pending(long id, Request request) {
    }

    private final ElevatorConfig config;
    private final Dispatcher dispatcher;
    private final Consumer<TickReport.Served> listener;
    private final BlockingQueue<Pending> inbox;
    private final ArrayDeque<Pending> carried = new ArrayDeque<>();
    private final List<Car> cars = new ArrayList<>();
    private final AtomicLong nextId = new AtomicLong();
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicReference<Thread> owner = new AtomicReference<>();
    private final AtomicReference<Snapshot> published;
    private long tick;
    private long served;

    public ElevatorController(ElevatorConfig config, Dispatcher dispatcher, Consumer<TickReport.Served> listener) {
        if (config == null || dispatcher == null || listener == null) {
            throw new IllegalArgumentException("config, dispatcher and listener are required");
        }
        this.config = config;
        this.dispatcher = dispatcher;
        this.listener = listener;
        this.inbox = new ArrayBlockingQueue<>(config.inboxCapacity());
        for (int i = 0; i < config.cars(); i++) {
            cars.add(new Car(i, config.doorTicks()));
        }
        this.published = new AtomicReference<>(buildSnapshot());
    }

    public ElevatorController(ElevatorConfig config) {
        this(config, new NearestCarDispatcher(), served -> {
        });
    }

    /** Accepts a request or says why not; never blocks. Accepted means the request is owed service. */
    public SubmitResult submit(Request request) {
        SubmitResult.Reason invalid = validate(request);
        if (invalid != null) {
            return new SubmitResult.Rejected(invalid);
        }
        long id = nextId.incrementAndGet();
        accepted.incrementAndGet();
        if (!inbox.offer(new Pending(id, request))) {
            accepted.decrementAndGet();
            return new SubmitResult.Rejected(SubmitResult.Reason.QUEUE_FULL);
        }
        return new SubmitResult.Accepted(id);
    }

    private SubmitResult.Reason validate(Request request) {
        return switch (request) {
            case Request.HallCall call -> {
                if (!floorExists(call.floor())) {
                    yield SubmitResult.Reason.INVALID_FLOOR;
                }
                boolean impossible = call.direction() == Direction.UP
                        ? call.floor() == config.floors() - 1
                        : call.floor() == 0;
                yield impossible ? SubmitResult.Reason.INVALID_DIRECTION : null;
            }
            case Request.CabinCall call -> {
                if (call.car() < 0 || call.car() >= config.cars()) {
                    yield SubmitResult.Reason.UNKNOWN_CAR;
                }
                yield floorExists(call.floor()) ? null : SubmitResult.Reason.INVALID_FLOOR;
            }
        };
    }

    private boolean floorExists(int floor) {
        return floor >= 0 && floor < config.floors();
    }

    /**
     * Advances the world by one tick: dispatch everything queued so far, then move every car one step.
     * If the dispatcher throws, the undispatched requests stay queued and the exception propagates.
     */
    public TickReport tick() {
        claimOwner();
        tick++;
        inbox.drainTo(carried, config.inboxCapacity());
        List<TickReport.Served> events = new ArrayList<>();
        while (!carried.isEmpty()) {
            dispatch(carried.peekFirst(), events);
            carried.removeFirst();
        }
        for (Car car : cars) {
            car.step(tick, events);
        }
        served += events.size();
        published.set(buildSnapshot());
        events.forEach(listener);
        return new TickReport(tick, events);
    }

    private void dispatch(Pending pending, List<TickReport.Served> events) {
        switch (pending.request()) {
            case Request.CabinCall call -> cars.get(call.car()).assignCabin(pending.id(), call.floor(), tick, events);
            case Request.HallCall call -> {
                List<CarView> views = cars.stream().map(Car::view).toList();
                int chosen = dispatcher.choose(call, views);
                if (chosen < 0 || chosen >= cars.size()) {
                    throw new IllegalStateException("dispatcher chose car " + chosen);
                }
                cars.get(chosen).assignHall(pending.id(), call.floor(), call.direction(), tick, events);
            }
        }
    }

    /** True while any request is queued or any car is moving, has doors open, or has stops. Owner thread only. */
    public boolean busy() {
        claimOwner();
        if (!carried.isEmpty() || !inbox.isEmpty()) {
            return true;
        }
        return cars.stream().anyMatch(car -> !car.idle());
    }

    /** Blocks until there is work, so an idle building costs no CPU. Owner thread only; interruptible. */
    public void awaitWork() throws InterruptedException {
        if (!busy()) {
            carried.addLast(inbox.take());
        }
    }

    public Snapshot snapshot() {
        return published.get();
    }

    /** Requests accepted by {@link #submit} so far; at rest it equals served plus pending. */
    public long accepted() {
        return accepted.get();
    }

    /** Requests accepted but not yet served, wherever they are. Owner thread only. */
    public long pending() {
        claimOwner();
        long total = carried.size() + inbox.size();
        for (Car car : cars) {
            total += car.pendingRequests();
        }
        return total;
    }

    /**
     * Upper bound on ticks from {@code submit} to service for one car, as argued in the lesson: one tick
     * in the inbox, two sweeps of {@code floors - 1} moves, and one door dwell for each of at most two
     * stops per floor, plus one dwell already in progress.
     */
    public static long worstCaseTicks(ElevatorConfig config) {
        long moves = 2L * (config.floors() - 1);
        long dwell = (2L * config.floors() + 1) * config.doorTicks();
        return 1 + moves + dwell;
    }

    private void claimOwner() {
        Thread current = Thread.currentThread();
        Thread existing = owner.compareAndExchange(null, current);
        if (existing != null && existing != current) {
            throw new IllegalStateException("tick() belongs to " + existing.getName() + ", not " + current.getName());
        }
    }

    private Snapshot buildSnapshot() {
        List<Snapshot.CarSnapshot> views = new ArrayList<>();
        for (Car car : cars) {
            views.add(car.snapshot());
        }
        return new Snapshot(tick, served, views);
    }
}
