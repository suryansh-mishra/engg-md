package lld.m04.umlclassdiagramsandrelationships;

/** Realization of {@link AccountFormatter}. */
public final class PlainFormatter implements AccountFormatter {
    @Override
    public String format(Account account) {
        return "balance=" + account.balance().toPlainString();
    }
}
