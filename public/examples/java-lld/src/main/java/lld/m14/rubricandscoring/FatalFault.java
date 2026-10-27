package lld.m14.rubricandscoring;

/** Faults that cap the overall score at 2 no matter how strong the other dimensions are. */
public enum FatalFault {
    CORE_CODE_DOES_NOT_COMPILE,
    NO_INVARIANTS_STATED,
    SHARED_MUTABLE_STATE_WITHOUT_CONCURRENCY_ACKNOWLEDGEMENT,
    MONEY_IN_DOUBLE
}
