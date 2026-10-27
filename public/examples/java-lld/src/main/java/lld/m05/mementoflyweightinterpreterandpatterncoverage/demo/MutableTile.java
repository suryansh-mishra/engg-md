package lld.m05.mementoflyweightinterpreterandpatterncoverage.demo;

/** Anti-example: a mutable "flyweight". Every cell shares it, so changing it for one cell changes it for all. */
public final class MutableTile {
    private boolean walkable = true;

    public void setWalkable(boolean walkable) {
        this.walkable = walkable;
    }

    public boolean walkable() {
        return walkable;
    }
}
