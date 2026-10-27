package lld.m05.cohesioncouplingandsrp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.util.List;
import lld.m05.cohesioncouplingandsrp.demo.InvoiceGod;
import org.junit.jupiter.api.Test;

class InvoiceSplitTest {

    private static final List<LineItem> LINES = List.of(
            new LineItem("pen", 3, new BigDecimal("1.10")),
            new LineItem("pad", 1, new BigDecimal("4.25")));

    @Test
    void taxRuleIsTestableWithoutFormattingOrOutput() {
        TaxCalculator tax = new TaxCalculator(new BigDecimal("18"));

        assertEquals(new BigDecimal("7.55"), tax.subtotal(LINES));
        assertEquals(new BigDecimal("1.36"), tax.tax(LINES));
    }

    @Test
    void taxRoundsHalfUpAtTheCent() {
        TaxCalculator tax = new TaxCalculator(new BigDecimal("10"));
        assertEquals(new BigDecimal("0.05"), tax.tax(List.of(new LineItem("x", 1, new BigDecimal("0.45")))));
        assertEquals(new BigDecimal("0.04"), tax.tax(List.of(new LineItem("x", 1, new BigDecimal("0.44")))));
    }

    @Test
    void layoutIsTestableWithoutAnyArithmetic() {
        String text = new InvoiceFormatter().format("Asha", LINES, new BigDecimal("7.55"), new BigDecimal("1.36"));

        assertEquals("""
                INVOICE for Asha
                pen x3 = 3.30
                pad x1 = 4.25
                subtotal 7.55
                tax 1.36
                total 8.91
                """, text);
    }

    @Test
    void serviceInvoicesAreIndependentOfEachOther() throws IOException {
        InvoiceService service = new InvoiceService(new TaxCalculator(new BigDecimal("18")), new InvoiceFormatter());
        StringBuilder first = new StringBuilder();
        StringBuilder second = new StringBuilder();

        service.write("Asha", LINES, first);
        service.write("Ben", List.of(new LineItem("pen", 1, new BigDecimal("1.00"))), second);

        assertTrue(first.toString().contains("subtotal 7.55"));
        assertTrue(second.toString().contains("subtotal 1.00"));
    }

    @Test
    void collaboratorsHoldNoMutableState() {
        for (Class<?> type : List.of(TaxCalculator.class, InvoiceFormatter.class, InvoiceService.class)) {
            for (Field field : type.getDeclaredFields()) {
                assertTrue(Modifier.isFinal(field.getModifiers()), type.getSimpleName() + "." + field.getName());
            }
        }
    }

    @Test
    void invalidInputsAreRejectedAtTheirOwnBoundary() {
        assertThrows(IllegalArgumentException.class, () -> new TaxCalculator(new BigDecimal("-1")));
        assertThrows(IllegalArgumentException.class, () -> new LineItem("pen", 0, BigDecimal.ONE));
    }

    @Test
    void godClassLeaksOneInvoiceIntoTheNext() {
        StringBuilder out = new StringBuilder();
        InvoiceGod god = new InvoiceGod(new BigDecimal("18"), out);
        god.addLine("pen", 3, new BigDecimal("1.10"));
        god.writeInvoice("Asha");
        god.addLine("pad", 1, new BigDecimal("4.25"));
        god.writeInvoice("Ben");

        String text = out.toString();
        assertTrue(text.contains("INVOICE for Ben\nsubtotal 7.55"), "Ben is billed for Asha's pens");
        assertTrue(text.contains("lines 2"));
    }
}
