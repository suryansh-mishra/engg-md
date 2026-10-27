package lld.m02.encapsulationimmutabilityanddefensivecopies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class EncapsulationImmutabilityAndDefensiveCopiesTest {

    @Test
    void mutatingTheSourceListCannotChangeTheSchedule() {
        List<Integer> source = new ArrayList<>(List.of(540, 600, 660));

        Schedule schedule = Schedule.of(source);
        source.add(720);
        source.set(0, 1);

        assertEquals(List.of(540, 600, 660), schedule.startMinutes());
    }

    @Test
    void theExposedListCannotBeModifiedByCallers() {
        Schedule schedule = Schedule.of(List.of(540, 600));

        assertThrows(UnsupportedOperationException.class, () -> schedule.startMinutes().add(1));
        assertThrows(UnsupportedOperationException.class, () -> schedule.startMinutes().set(0, 1));
    }

    @Test
    void aViewDoesNotProtectAgainstTheOriginalOwner() {
        List<Integer> source = new ArrayList<>(List.of(540, 600));
        ViewSchedule view = new ViewSchedule(source);

        source.add(1);

        assertEquals(List.of(540, 600, 1), view.startMinutes()); // the "immutable" object changed
    }

    @Test
    void listCopyOfRejectsNullElementsAndInvalidValuesAreRejected() {
        assertThrows(NullPointerException.class, () -> Schedule.of(Arrays.asList(540, null)));
        assertThrows(IllegalArgumentException.class, () -> Schedule.of(List.of(-1)));
        assertThrows(IllegalArgumentException.class, () -> Schedule.of(List.of(1440)));
        assertThrows(IllegalArgumentException.class, () -> Schedule.of(List.of(600, 600)));
        assertThrows(IllegalArgumentException.class, () -> Schedule.of(List.of(600, 540)));
    }

    @Test
    void anEmptyScheduleIsAllowed() {
        assertEquals(0, Schedule.of(List.of()).size());
    }
}
