package lld.m05.cohesioncouplingandsrp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Reason to change: how an invoice looks. Pure formatting; it computes nothing about money.
 *
 * <p>Thread safety: stateless.
 */
public final class InvoiceFormatter {

    public String format(String customer, List<LineItem> lines, BigDecimal subtotal, BigDecimal tax) {
        StringBuilder out = new StringBuilder("INVOICE for ").append(customer).append('\n');
        for (LineItem line : lines) {
            out.append(line.sku()).append(" x").append(line.quantity()).append(" = ")
                    .append(line.total().setScale(2, RoundingMode.HALF_UP).toPlainString()).append('\n');
        }
        out.append("subtotal ").append(subtotal.setScale(2, RoundingMode.HALF_UP).toPlainString()).append('\n');
        out.append("tax ").append(tax.toPlainString()).append('\n');
        out.append("total ").append(subtotal.add(tax).setScale(2, RoundingMode.HALF_UP).toPlainString()).append('\n');
        return out.toString();
    }
}
