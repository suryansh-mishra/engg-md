package lld.m06.publicapisurfaceandminimalinterfaces;

import java.util.Set;

/** The only way to obtain an implementation. The concrete class stays package-private. */
public final class SeatDesks {

    private SeatDesks() {
    }

    public static SeatDesk inMemory(Set<String> seatIds) {
        return new InMemorySeatDesk(seatIds);
    }
}
