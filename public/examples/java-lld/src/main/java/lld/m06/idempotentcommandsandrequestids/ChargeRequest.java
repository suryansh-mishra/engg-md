package lld.m06.idempotentcommandsandrequestids;

import java.util.Objects;

/** A command plus the caller-chosen key that names this logical attempt. Immutable. */
public record ChargeRequest(String idempotencyKey, String accountId, long amountMinor, String currency) {

    public static final int MAX_KEY_LENGTH = 255;

    public ChargeRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(currency, "currency");
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("idempotencyKey must be 1.." + MAX_KEY_LENGTH + " characters");
        }
        if (accountId.isBlank()) {
            throw new IllegalArgumentException("accountId must not be blank");
        }
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be > 0");
        }
        if (currency.length() != 3) {
            throw new IllegalArgumentException("currency must be a three-letter code");
        }
    }

    /** What the key vouches for: every field except the key. Same key + different fingerprint is a conflict. */
    Fingerprint fingerprint() {
        return new Fingerprint(accountId, amountMinor, currency);
    }

    record Fingerprint(String accountId, long amountMinor, String currency) {
    }
}
