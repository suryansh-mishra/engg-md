package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.HashMap;
import java.util.Map;

/**
 * The flyweight factory. It returns one canonical instance per name and refuses a second definition of the
 * same name with different attributes. The pool never evicts, so its key space must be small and known in
 * advance; do not key it by user input. Thread safe.
 */
public final class TilePool {
    private final Map<String, TileType> pool = new HashMap<>();

    public synchronized TileType intern(String name, char glyph, boolean walkable) {
        TileType candidate = new TileType(name, glyph, walkable);
        TileType existing = pool.putIfAbsent(name, candidate);
        if (existing == null) {
            return candidate;
        }
        if (!existing.equals(candidate)) {
            throw new IllegalArgumentException("tile " + name + " already defined as " + existing);
        }
        return existing;
    }

    public synchronized int size() {
        return pool.size();
    }
}
