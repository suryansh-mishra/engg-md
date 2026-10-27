package lld.m06.idempotentcommandsandrequestids;

/** The side-effecting dependency. Returns a provider reference; may throw to signal a failed or unknown outcome. */
@FunctionalInterface
public interface Gateway {

    String charge(String accountId, long amountMinor, String currency);
}
