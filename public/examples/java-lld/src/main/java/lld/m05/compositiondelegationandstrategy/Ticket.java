package lld.m05.compositiondelegationandstrategy;

import java.time.Instant;
import java.util.Objects;

public record Ticket(long number, int spotId, String plate, Instant parkedAt) {
    public Ticket {
        Objects.requireNonNull(plate, "plate");
        Objects.requireNonNull(parkedAt, "parkedAt");
    }
}
