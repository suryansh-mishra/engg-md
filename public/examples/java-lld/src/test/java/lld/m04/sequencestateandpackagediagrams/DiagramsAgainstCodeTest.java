package lld.m04.sequencestateandpackagediagrams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lld.m04.sequencestateandpackagediagrams.OrderFlow.Inventory;
import lld.m04.sequencestateandpackagediagrams.OrderFlow.Outcome;
import lld.m04.sequencestateandpackagediagrams.OrderFlow.Payments;
import lld.m04.sequencestateandpackagediagrams.sample.infra.TextReceipt;
import lld.m04.sequencestateandpackagediagrams.sample.domain.Price;
import org.junit.jupiter.api.Test;

class DiagramsAgainstCodeTest {

    private static final String BASE = "lld.m04.sequencestateandpackagediagrams.sample";

    private static final class RecordingInventory implements Inventory {
        private final MessageLog log;
        private final boolean inStock;

        RecordingInventory(MessageLog log, boolean inStock) {
            this.log = log;
            this.inStock = inStock;
        }

        @Override
        public boolean reserve(String sku, int quantity) {
            log.send("OrderFlow", "Inventory", "reserve");
            return inStock;
        }

        @Override
        public void release(String sku, int quantity) {
            log.send("OrderFlow", "Inventory", "release");
        }
    }

    private static Payments recordingPayments(MessageLog log, boolean accept) {
        return (customer, cents) -> {
            log.send("OrderFlow", "Payments", "charge");
            return accept;
        };
    }

    @Test
    void happyPathMatchesTheSequenceDiagram() {
        MessageLog log = new MessageLog();
        OrderFlow flow = new OrderFlow(new RecordingInventory(log, true), recordingPayments(log, true));

        assertEquals(Outcome.PLACED, flow.place("ana", "sku-1", 2, 500));

        assertEquals(SequenceSpec.parse("""
                OrderFlow -> Inventory : reserve
                OrderFlow -> Payments : charge
                """), log.lines());
    }

    @Test
    void declinedPaymentTakesTheAltBranchAndReleasesStock() {
        MessageLog log = new MessageLog();
        OrderFlow flow = new OrderFlow(new RecordingInventory(log, true), recordingPayments(log, false));

        assertEquals(Outcome.PAYMENT_DECLINED, flow.place("ana", "sku-1", 2, 500));

        assertEquals(SequenceSpec.parse("""
                OrderFlow -> Inventory : reserve
                OrderFlow -> Payments : charge
                OrderFlow -> Inventory : release
                """), log.lines());
    }

    @Test
    void outOfStockNeverReachesPayments() {
        MessageLog log = new MessageLog();
        OrderFlow flow = new OrderFlow(new RecordingInventory(log, false), recordingPayments(log, true));

        assertEquals(Outcome.OUT_OF_STOCK, flow.place("ana", "sku-1", 2, 500));

        assertEquals(List.of("OrderFlow -> Inventory : reserve"), log.lines());
    }

    @Test
    void malformedSequenceLineIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SequenceSpec.parse("A calls B"));
    }

    @Test
    void stateDiagramEdgesEqualTheImplementedTransitionFunction() {
        Set<String> drawn = StateSpec.parse("""
                LOCKED -COIN-> UNLOCKED
                UNLOCKED -PUSH-> LOCKED
                """);
        assertEquals(drawn, StateSpec.implemented());
    }

    @Test
    void anExtraDrawnEdgeIsCaught() {
        Set<String> drawn = StateSpec.parse("""
                LOCKED -COIN-> UNLOCKED
                UNLOCKED -PUSH-> LOCKED
                LOCKED -PUSH-> LOCKED
                """);
        assertTrue(!drawn.equals(StateSpec.implemented()));
        assertThrows(IllegalArgumentException.class, () -> StateSpec.parse("LOCKED -COIN-> UNLOCKED\nLOCKED -COIN-> UNLOCKED"));
    }

    @Test
    void packageDiagramHoldsForTheSampleSource() {
        Map<String, Set<String>> allowed = Map.of(
                "domain", Set.of(),
                "app", Set.of("domain"),
                "infra", Set.of("app", "domain"));

        assertEquals(List.of(), PackageRules.violations(Path.of("src/main/java"), BASE, allowed));
    }

    @Test
    void stricterDiagramReportsTheInfraImports() {
        Map<String, Set<String>> stricter = Map.of(
                "domain", Set.of(),
                "app", Set.of("domain"),
                "infra", Set.of("domain"));

        List<String> problems = PackageRules.violations(Path.of("src/main/java"), BASE, stricter);

        assertEquals(List.of("infra must not depend on app (TextReceipt.java)"), problems);
    }

    @Test
    void importScannerSeesOnlyImportLines() {
        String source = "import " + BASE + ".infra.TextReceipt;\nclass X { Object o = " + BASE + ".app.Basket.class; }";
        assertEquals(Set.of("infra"), PackageRules.importedSubpackages(source, BASE));
        assertEquals("TOTAL 300", new TextReceipt().render(List.of(new Price(100), new Price(200))));
    }
}
