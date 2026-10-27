package lld.m05.constructionfactoriesandbuilders;

import java.util.List;
import java.util.Objects;

/** One export row. */
public record Row(List<String> cells) {
    public Row {
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
    }

    public static Row of(String... cells) {
        return new Row(List.of(cells));
    }
}
