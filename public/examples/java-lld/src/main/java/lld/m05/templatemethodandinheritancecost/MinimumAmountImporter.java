package lld.m05.templatemethodandinheritancecost;

/** Overrides the {@code accept} hook to drop entries below a threshold. Immutable once built. */
public final class MinimumAmountImporter extends CsvImporter {
    private final int minimum;

    public MinimumAmountImporter(int minimum) {
        this.minimum = minimum;
    }

    @Override
    protected boolean accept(Entry entry) {
        return entry.amount() >= minimum;
    }
}
