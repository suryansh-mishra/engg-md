package lld.m02.packagesaccessstaticandnestedtypes.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import lld.m02.packagesaccessstaticandnestedtypes.client.LedgerClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** In the same package as Ledger, so it may use package-private members. */
class PackagesAccessStaticAndNestedTypesTest {

    @BeforeEach
    void resetSharedStaticState() {
        Ledger.resetCreatedCountForTests();
    }

    @Test
    void sameBlockOfCodeInThePackageCanSeePackagePrivateTypes() {
        Ledger ledger = Ledger.named("main");
        ledger.post("cash", 500);

        List<Posting> snapshot = ledger.postingsSnapshot();

        assertEquals(new Posting("cash", 500), snapshot.get(0));
        assertEquals("cash:500", snapshot.get(0).describe());
    }

    @Test
    void anotherPackageUsesOnlyThePublicApi() {
        Ledger sample = LedgerClient.sampleLedger();

        assertEquals("cash:500", LedgerClient.firstLine(sample));
        assertEquals("(empty)", LedgerClient.firstLine(Ledger.named("empty")));
    }

    @Test
    void innerCursorReadsTheStateOfTheLedgerThatCreatedIt() {
        Ledger ledger = Ledger.named("main");
        Ledger.Cursor cursor = ledger.cursor();
        assertFalse(cursor.hasNext());

        ledger.post("cash", 100); // the cursor sees this through its hidden outer reference

        assertTrue(cursor.hasNext());
        assertEquals("cash:100", cursor.next());
    }

    @Test
    void staticNestedBuilderNeedsNoLedgerInstance() {
        Ledger ledger = new Ledger.Builder("built").post("a", 1).post("b", 2).build();

        assertEquals(2, ledger.size());
    }

    @Test
    void staticFieldIsSharedByEveryInstance() {
        Ledger.named("one");
        Ledger.named("two");
        new Ledger.Builder("three");

        assertEquals(3, Ledger.ledgersCreated());
    }

    @Test
    void postRejectsZeroAndOversizedAmounts() {
        Ledger ledger = Ledger.named("main");

        assertThrows(IllegalArgumentException.class, () -> ledger.post("a", 0));
        assertThrows(IllegalArgumentException.class, () -> ledger.post("a", Ledger.MAX_POSTING_CENTS + 1));
    }
}
