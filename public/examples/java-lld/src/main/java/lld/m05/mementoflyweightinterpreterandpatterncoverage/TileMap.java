package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;

/** A grid of references to shared {@link TileType} objects; each cell costs one reference, not one tile. Not thread safe. */
public final class TileMap {
    private final int width;
    private final int height;
    private final TileType[] cells;

    public TileMap(int width, int height, TileType fill) {
        if (width < 1 || height < 1) {
            throw new IllegalArgumentException("size must be positive");
        }
        this.width = width;
        this.height = height;
        this.cells = new TileType[Math.multiplyExact(width, height)];
        Arrays.fill(cells, Objects.requireNonNull(fill, "fill"));
    }

    public void set(int x, int y, TileType type) {
        cells[index(x, y)] = Objects.requireNonNull(type, "type");
    }

    public TileType at(int x, int y) {
        return cells[index(x, y)];
    }

    public String row(int y) {
        StringBuilder sb = new StringBuilder(width);
        for (int x = 0; x < width; x++) {
            sb.append(at(x, y).glyph());
        }
        return sb.toString();
    }

    /** Number of distinct objects referenced by the grid, counted by identity. */
    public int distinctObjects() {
        IdentityHashMap<TileType, Boolean> seen = new IdentityHashMap<>();
        for (TileType t : cells) {
            seen.put(t, Boolean.TRUE);
        }
        return seen.size();
    }

    private int index(int x, int y) {
        Objects.checkIndex(x, width);
        Objects.checkIndex(y, height);
        return y * width + x;
    }
}
