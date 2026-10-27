package lld.m05.adapterandfacadeatboundaries;

/** What our domain wants to know about a charge attempt. Unavailable means the result is unknown. */
public sealed interface Outcome {
    record Approved(String reference) implements Outcome {}

    record Declined(String reason) implements Outcome {}

    record Unavailable(String detail) implements Outcome {}
}
