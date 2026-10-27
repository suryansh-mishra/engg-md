package lld.m05.cohesioncouplingandsrp;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Reason to change: the workflow that connects the parts. It owns no rule and no layout; it asks
 * the tax calculator, asks the formatter, and hands the text to the destination it was given.
 *
 * <p>Thread safety: stateless apart from its collaborators, which are immutable.
 */
public final class InvoiceService {
    private final TaxCalculator taxes;
    private final InvoiceFormatter formatter;

    public InvoiceService(TaxCalculator taxes, InvoiceFormatter formatter) {
        this.taxes = Objects.requireNonNull(taxes, "taxes");
        this.formatter = Objects.requireNonNull(formatter, "formatter");
    }

    public void write(String customer, List<LineItem> lines, Appendable destination) throws IOException {
        Objects.requireNonNull(customer, "customer");
        Objects.requireNonNull(destination, "destination");
        List<LineItem> snapshot = List.copyOf(lines);
        destination.append(formatter.format(customer, snapshot, taxes.subtotal(snapshot), taxes.tax(snapshot)));
    }
}
