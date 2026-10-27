package lld.m06.idempotentcommandsandrequestids;

import java.time.Instant;

/** Immutable result. Every replay of the same key hands out this same object, so nobody can alter the record. */
public record ChargeReceipt(String receiptId, String idempotencyKey, String accountId, long amountMinor,
                            String currency, Instant createdAt) {
}
