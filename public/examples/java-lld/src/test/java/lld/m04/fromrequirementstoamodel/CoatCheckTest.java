package lld.m04.fromrequirementstoamodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import lld.m04.fromrequirementstoamodel.CoatCheck.Coat;
import lld.m04.fromrequirementstoamodel.CoatCheck.NoFreeHookException;
import lld.m04.fromrequirementstoamodel.CoatCheck.Ticket;
import lld.m04.fromrequirementstoamodel.CoatCheck.UnknownTicketException;
import lld.m04.fromrequirementstoamodel.demo.DescriptionKeyedCoatCheck;
import org.junit.jupiter.api.Test;

class CoatCheckTest {

    @Test
    void identicalDescriptionsGetDistinctTicketsAndComeBackSeparately() {
        CoatCheck check = new CoatCheck(2);
        Ticket first = check.checkIn(new Coat("black wool"));
        Ticket second = check.checkIn(new Coat("black wool"));

        assertNotEquals(first, second);
        assertEquals(2, check.occupiedHooks());
        check.retrieve(second);
        assertEquals(1, check.occupiedHooks());
        check.retrieve(first);
        assertEquals(0, check.occupiedHooks());
    }

    @Test
    void fullCoatCheckRejectsWithoutChangingState() {
        CoatCheck check = new CoatCheck(1);
        Ticket kept = check.checkIn(new Coat("red"));

        assertThrows(NoFreeHookException.class, () -> check.checkIn(new Coat("blue")));

        assertEquals(1, check.occupiedHooks());
        assertEquals(new Coat("red"), check.retrieve(kept));
    }

    @Test
    void ticketWorksOnceAndFreesTheHook() {
        CoatCheck check = new CoatCheck(1);
        Ticket ticket = check.checkIn(new Coat("green"));
        check.retrieve(ticket);

        assertThrows(UnknownTicketException.class, () -> check.retrieve(ticket));
        check.checkIn(new Coat("yellow"));
        assertEquals(1, check.occupiedHooks());
    }

    @Test
    void neverIssuedTicketIsRejected() {
        CoatCheck check = new CoatCheck(3);
        assertThrows(UnknownTicketException.class, () -> check.retrieve(new Ticket(99)));
    }

    @Test
    void descriptionAsIdentityLosesACoat() {
        DescriptionKeyedCoatCheck broken = new DescriptionKeyedCoatCheck();
        broken.checkIn("black wool", "guest-A");
        broken.checkIn("black wool", "guest-B");

        assertEquals(1, broken.coatsOnHooks(), "two physical coats, one map entry");
        assertEquals("guest-B", broken.ownerOf("black wool"));
    }

    @Test
    void scopeSheetEnforcesItsOwnRules() {
        List<String> requirements = List.of("issue ticket", "limit hooks", "return once");
        List<String> nonGoals = List.of("lost tickets", "payments", "persistence");
        ScopeSheet sheet = new ScopeSheet(requirements, nonGoals);
        assertEquals(3, sheet.requirements().size());

        List<String> seven = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            seven.add("r" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> new ScopeSheet(seven, nonGoals));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopeSheet(requirements, List.of("lost tickets", "payments")));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopeSheet(requirements, List.of("issue ticket", "payments", "persistence")));
    }
}
