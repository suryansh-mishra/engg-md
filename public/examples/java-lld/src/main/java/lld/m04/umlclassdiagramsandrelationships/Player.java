package lld.m04.umlclassdiagramsandrelationships;

import java.util.Objects;

/** Independent part of a shared aggregation: a player exists, and can be in several teams, without any team. */
public final class Player {

    private final String name;

    public Player(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public String name() {
        return name;
    }
}
