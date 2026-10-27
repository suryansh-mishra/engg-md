package lld.m02.packagesaccessstaticandnestedtypes.client;

import lld.m02.packagesaccessstaticandnestedtypes.ledger.Ledger;

/**
 * Lives in a different package, so it can use only the public API of {@link Ledger}. Trying
 * to touch {@code postingsSnapshot()} or {@code Posting} from here is a compile-time error.
 */
public final class LedgerClient {

    private LedgerClient() {}

    public static String firstLine(Ledger ledger) {
        Ledger.Cursor cursor = ledger.cursor();
        return cursor.hasNext() ? cursor.next() : "(empty)";
    }

    public static Ledger sampleLedger() {
        return new Ledger.Builder("sample").post("cash", 500).post("fees", -25).build();
    }
}
