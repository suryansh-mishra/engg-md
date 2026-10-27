package lld.m02.recordsenumsandsealedtypes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecordsEnumsAndSealedTypesTest {

    @Test
    void recordsCompareByComponentsAndPrintTheirComponents() {
        Command.Deposit a = new Command.Deposit("acct-1", 500);
        Command.Deposit b = new Command.Deposit("acct-1", 500);

        assertNotSame(a, b);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals("Deposit[accountId=acct-1, amountCents=500]", a.toString());
    }

    @Test
    void canonicalConstructorValidationRejectsIllegalValues() {
        assertThrows(IllegalArgumentException.class, () -> new Command.Open(" "));
        assertThrows(IllegalArgumentException.class, () -> new Command.Deposit("a", 0));
        assertThrows(IllegalArgumentException.class, () -> new Command.Deposit("a", -5));
        assertThrows(IllegalArgumentException.class, () -> new Command.Close(null));
    }

    @Test
    void exhaustiveSwitchHandlesEveryVariant() {
        assertEquals("open a", CommandAudit.describe(new Command.Open("a")));
        assertEquals("deposit 250 cents to a", CommandAudit.describe(new Command.Deposit("a", 250)));
        assertEquals("close a", CommandAudit.describe(new Command.Close("a")));
        assertEquals(250L, CommandAudit.depositedCents(new Command.Deposit("a", 250)));
        assertEquals(0L, CommandAudit.depositedCents(new Command.Close("a")));
    }

    @Test
    void recordWithListComponentCopiesIt() {
        List<String> ids = new ArrayList<>(List.of("a", "b"));
        Batch batch = new Batch("nightly", ids);

        ids.add("c");

        assertEquals(List.of("a", "b"), batch.accountIds());
    }

    @Test
    void enumConstantsCarryDataAndLookupFailsLoudly() {
        assertEquals(10, Priority.URGENT.weight());
        assertEquals(Priority.NORMAL, Priority.fromWeight(5));
        assertEquals("today", Priority.URGENT.label());
        assertThrows(IllegalArgumentException.class, () -> Priority.fromWeight(7));
        assertEquals(Priority.LOW, Priority.valueOf("LOW"));
        assertThrows(IllegalArgumentException.class, () -> Priority.valueOf("low"));
    }
}
