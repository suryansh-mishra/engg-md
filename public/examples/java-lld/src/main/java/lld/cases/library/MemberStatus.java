package lld.cases.library;

/** Immutable snapshot of one member account. */
public record MemberStatus(int activeLoans, long outstandingFineCents) {
}
