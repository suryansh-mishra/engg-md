package lld.m05.cohesioncouplingandsrp.demo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import lld.m05.cohesioncouplingandsrp.LineItem;

/**
 * Deliberately low cohesion: tax rule, layout and delivery in one class sharing mutable scratch
 * state. A change to any one of the three touches this class, and the shared {@code lines} field
 * makes a second invoice inherit the first one's lines.
 */
public final class InvoiceGod {
    private final BigDecimal ratePercent;
    private final StringBuilder out;
    private final List<LineItem> lines = new ArrayList<>();
    private BigDecimal subtotal = BigDecimal.ZERO;

    public InvoiceGod(BigDecimal ratePercent, StringBuilder out) {
        this.ratePercent = ratePercent;
        this.out = out;
    }

    public void addLine(String sku, int quantity, BigDecimal unitPrice) {
        LineItem line = new LineItem(sku, quantity, unitPrice);
        lines.add(line);
        subtotal = subtotal.add(line.total());
    }

    public void writeInvoice(String customer) {
        BigDecimal tax = subtotal.multiply(ratePercent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        out.append("INVOICE for ").append(customer).append('\n');
        out.append("subtotal ").append(subtotal.setScale(2, RoundingMode.HALF_UP).toPlainString()).append('\n');
        out.append("tax ").append(tax.toPlainString()).append('\n');
        out.append("lines ").append(lines.size()).append('\n');
    }
}
