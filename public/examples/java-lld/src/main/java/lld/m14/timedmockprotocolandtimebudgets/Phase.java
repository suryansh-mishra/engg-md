package lld.m14.timedmockprotocolandtimebudgets;

import java.util.List;

/** The six phases of a mock, each with the first thing to cut when the clock says you are late. */
public enum Phase {
    CLARIFY("Shrink to three requirements and three non-goals; state assumptions aloud instead of debating them."),
    MODEL("Write the invariants first; defer value objects you can name in one line."),
    API("Keep only the methods the main flow needs; list the rest aloud as extensions."),
    CORE_CODE("Code the happy path and one invariant check; leave secondary overloads as signatures."),
    CONCURRENCY_AND_TESTS("Name the guard, write one invariant test and one forced interleaving; list the rest."),
    EXTENSIONS_AND_BOUNDARY("Say two extensions and one production-boundary sentence aloud.");

    /** Things that are never cut, however late: they decide the rubric's critical dimensions and fatal faults. */
    public static final List<String> NEVER_CUT = List.of(
            "invariants stated",
            "core code compiles",
            "shared state acknowledged with a named guard",
            "money not in double");

    private final String cutIfLate;

    Phase(String cutIfLate) {
        this.cutIfLate = cutIfLate;
    }

    public String cutIfLate() {
        return cutIfLate;
    }
}
