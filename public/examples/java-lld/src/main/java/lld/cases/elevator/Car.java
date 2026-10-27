package lld.cases.elevator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.TreeMap;

/**
 * One car's state machine. Not thread-safe: only the controller's owner thread touches it.
 *
 * <p>Safety rule: a car only changes floor in {@code step} when its mode is IDLE or MOVING, and the
 * DOORS_OPEN to IDLE transition consumes a tick, so the doors are always seen closed before any
 * movement.
 */
final class Car {
    private enum Tag {
        UP,
        DOWN,
        ANY;

        static Tag of(Direction direction) {
            return direction == Direction.UP ? UP : DOWN;
        }
    }

    private final int index;
    private final int doorTicks;
    private int floor;
    private CarMode mode = CarMode.IDLE;
    private Direction heading = Direction.UP;
    private int doorTicksLeft;
    private final TreeMap<Integer, EnumMap<Tag, List<Long>>> stops = new TreeMap<>();

    Car(int index, int doorTicks) {
        this.index = index;
        this.doorTicks = doorTicks;
    }

    void assignHall(long id, int atFloor, Direction direction, long tick, List<TickReport.Served> out) {
        assign(id, atFloor, Tag.of(direction), tick, out);
    }

    void assignCabin(long id, int atFloor, long tick, List<TickReport.Served> out) {
        assign(id, atFloor, Tag.ANY, tick, out);
    }

    /** A request for the floor where the doors are already open is served now and does not extend the dwell. */
    private void assign(long id, int atFloor, Tag tag, long tick, List<TickReport.Served> out) {
        if (mode == CarMode.DOORS_OPEN && atFloor == floor) {
            out.add(new TickReport.Served(id, index, floor, tick));
            return;
        }
        stops.computeIfAbsent(atFloor, f -> new EnumMap<>(Tag.class))
                .computeIfAbsent(tag, t -> new ArrayList<>())
                .add(id);
    }

    void step(long tick, List<TickReport.Served> out) {
        if (mode == CarMode.DOORS_OPEN) {
            doorTicksLeft--;
            if (doorTicksLeft == 0) {
                mode = CarMode.IDLE;
            }
            return;
        }
        if (shouldStopHere()) {
            openDoors(tick, out);
            return;
        }
        if (stops.isEmpty()) {
            mode = CarMode.IDLE;
            return;
        }
        if (!stopsBeyond(heading)) {
            heading = heading.opposite();
        }
        floor += heading.delta();
        mode = CarMode.MOVING;
        if (shouldStopHere()) {
            openDoors(tick, out);
        }
    }

    /** Stop for a request that matches the direction of travel, any cabin call, or when nothing lies ahead. */
    private boolean shouldStopHere() {
        EnumMap<Tag, List<Long>> here = stops.get(floor);
        if (here == null) {
            return false;
        }
        return here.containsKey(Tag.ANY) || here.containsKey(Tag.of(heading)) || !stopsBeyond(heading);
    }

    private boolean stopsBeyond(Direction direction) {
        return direction == Direction.UP ? stops.higherKey(floor) != null : stops.lowerKey(floor) != null;
    }

    private void openDoors(long tick, List<TickReport.Served> out) {
        mode = CarMode.DOORS_OPEN;
        doorTicksLeft = doorTicks;
        EnumMap<Tag, List<Long>> here = stops.get(floor);
        boolean turningPoint = !stopsBeyond(heading);
        List<Long> ids = new ArrayList<>();
        for (Tag tag : Tag.values()) {
            if (turningPoint || tag == Tag.ANY || tag == Tag.of(heading)) {
                List<Long> served = here.remove(tag);
                if (served != null) {
                    ids.addAll(served);
                }
            }
        }
        if (here.isEmpty()) {
            stops.remove(floor);
        }
        Collections.sort(ids);
        for (long id : ids) {
            out.add(new TickReport.Served(id, index, floor, tick));
        }
    }

    boolean idle() {
        return mode == CarMode.IDLE && stops.isEmpty();
    }

    int pendingRequests() {
        int total = 0;
        for (EnumMap<Tag, List<Long>> perFloor : stops.values()) {
            for (List<Long> ids : perFloor.values()) {
                total += ids.size();
            }
        }
        return total;
    }

    CarView view() {
        return new CarView(index, floor, mode, heading, pendingRequests());
    }

    Snapshot.CarSnapshot snapshot() {
        return new Snapshot.CarSnapshot(index, floor, mode, heading, doorTicksLeft, List.copyOf(stops.keySet()));
    }
}
