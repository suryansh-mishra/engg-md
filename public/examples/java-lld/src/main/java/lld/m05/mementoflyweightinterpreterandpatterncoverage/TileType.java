package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.Objects;

/**
 * The flyweight. Its fields are the intrinsic state: identical for every cell of this type, so one instance
 * is shared. Where the tile is drawn is extrinsic and is passed in by the caller. Immutable, so sharing is safe.
 */
public record TileType(String name, char glyph, boolean walkable) {
    public TileType {
        Objects.requireNonNull(name, "name");
    }

    public String describe(int x, int y) {
        return name + "@" + x + "," + y + (walkable ? "" : " (blocked)");
    }
}
