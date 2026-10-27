package lld.cases.elevator;

public enum Direction {
    UP(1),
    DOWN(-1);

    private final int delta;

    Direction(int delta) {
        this.delta = delta;
    }

    /** Floor change for one tick of travel in this direction. */
    public int delta() {
        return delta;
    }

    public Direction opposite() {
        return this == UP ? DOWN : UP;
    }
}
