package lld.cases.elevator;

/** A button press. Floors are 0-based; cars are numbered from 0. */
public sealed interface Request {
    /** A call from a landing: "I am at {@code floor} and want to go {@code direction}". */
    record HallCall(int floor, Direction direction) implements Request {
        public HallCall {
            if (direction == null) {
                throw new IllegalArgumentException("direction is required");
            }
        }
    }

    /** A destination chosen inside car {@code car}. */
    record CabinCall(int car, int floor) implements Request {
    }
}
