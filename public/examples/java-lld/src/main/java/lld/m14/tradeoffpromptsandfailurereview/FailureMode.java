package lld.m14.tradeoffpromptsandfailurereview;

import lld.m14.rubricandscoring.Dimension;

/** The failure-mode catalogue used to tag what went wrong in a mock transcript. */
public enum FailureMode {
    NO_NON_GOALS(Dimension.REQUIREMENTS, "Scope stated without non-goals, so later additions have no boundary."),
    CODED_BEFORE_CLARIFYING(Dimension.REQUIREMENTS, "Started typing before requirements and assumptions were agreed."),
    INVARIANT_WITHOUT_OWNER(Dimension.MODEL, "An invariant is named but no type or method enforces it."),
    ANEMIC_MODEL(Dimension.MODEL, "Entities hold data and a service holds every rule, so nothing guards state."),
    VAGUE_FAILURE_CONTRACT(Dimension.API, "Methods do not say what happens on invalid input or a taken resource."),
    LEAKED_MUTABLE_STATE(Dimension.CODE, "A getter or constructor shares a mutable collection with the caller."),
    BROKEN_EQUALS_HASHCODE(Dimension.CODE, "Equality and hashing disagree or depend on mutable fields."),
    MONEY_AS_DOUBLE(Dimension.CODE, "Currency amounts held in floating point."),
    WALL_CLOCK_IN_LOGIC(Dimension.CODE, "Business logic reads the system clock directly, so it cannot be tested."),
    SWALLOWED_FAILURE(Dimension.CODE, "An exception is caught and a success-shaped result returned."),
    CHECK_THEN_ACT(Dimension.CONCURRENCY, "A check and the action it guards are separate steps with no guard."),
    GUARD_NOT_NAMED(Dimension.CONCURRENCY, "Locks appear but the data each one guards is never stated."),
    UNTESTED_INTERLEAVING(Dimension.TESTING, "Concurrency is claimed correct but no forced-interleaving test exists."),
    HAPPY_PATH_ONLY_TESTS(Dimension.TESTING, "Tests cover the success path; invariants and illegal transitions are untested."),
    PATTERN_WITHOUT_CHANGE_AXIS(Dimension.TRADEOFFS, "A pattern is applied with no named axis of change that justifies it."),
    SILENT_PRODUCTION_BOUNDARY(Dimension.TRADEOFFS, "Never says what changes with a database or several nodes.");

    private final Dimension dimension;
    private final String description;

    FailureMode(Dimension dimension, String description) {
        this.dimension = dimension;
        this.description = description;
    }

    public Dimension dimension() {
        return dimension;
    }

    public String description() {
        return description;
    }
}
