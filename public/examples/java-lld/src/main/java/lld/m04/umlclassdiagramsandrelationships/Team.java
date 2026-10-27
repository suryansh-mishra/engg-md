package lld.m04.umlclassdiagramsandrelationships;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Shared aggregation: Team (whole, hollow diamond) groups 0..* Player. The players are created
 * elsewhere, may belong to several teams, and survive {@link #disband()}. Java records this only as
 * a collection field; nothing in the type says "aggregation". The lifetime statement is a design
 * decision, and the tests are what pin it down.
 *
 * <p>Thread safety: not thread-safe.
 */
public final class Team {

    private final String name;
    private final List<Player> players = new ArrayList<>();

    public Team(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public String name() {
        return name;
    }

    public void add(Player player) {
        Objects.requireNonNull(player, "player");
        if (!players.contains(player)) {
            players.add(player);
        }
    }

    public List<Player> players() {
        return Collections.unmodifiableList(players);
    }

    /** Dissolves the grouping only; the players are not touched. */
    public void disband() {
        players.clear();
    }
}
