package lld.cases.elevator;

import java.util.List;

/**
 * Cost = distance + 2 per pending stop + a penalty if the car is travelling away from the call.
 * Ties go to the lowest car number, so the choice is deterministic.
 */
public final class NearestCarDispatcher implements Dispatcher {
    static final int AWAY_PENALTY = 4;
    static final int STOP_WEIGHT = 2;

    @Override
    public int choose(Request.HallCall call, List<CarView> cars) {
        int best = -1;
        int bestCost = Integer.MAX_VALUE;
        for (CarView car : cars) {
            int cost = cost(call, car);
            if (cost < bestCost) {
                bestCost = cost;
                best = car.car();
            }
        }
        return best;
    }

    static int cost(Request.HallCall call, CarView car) {
        int cost = Math.abs(car.floor() - call.floor()) + STOP_WEIGHT * car.pendingStops();
        if (car.mode() == CarMode.MOVING && movingAway(car, call.floor())) {
            cost += AWAY_PENALTY;
        }
        return cost;
    }

    private static boolean movingAway(CarView car, int floor) {
        return car.heading() == Direction.UP ? car.floor() > floor : car.floor() < floor;
    }
}
