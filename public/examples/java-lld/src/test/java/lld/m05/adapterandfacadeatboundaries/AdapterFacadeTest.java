package lld.m05.adapterandfacadeatboundaries;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import lld.m05.adapterandfacadeatboundaries.demo.FloatingAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AdapterFacadeTest {
    private static final class RecordingGateway implements LegacyGateway {
        final List<String> calls = new ArrayList<>();
        private final String reply;
        private final boolean timeout;

        RecordingGateway(String reply, boolean timeout) {
            this.reply = reply;
            this.timeout = timeout;
        }

        @Override
        public String submit(String orderRef, long cents) throws LegacyTimeoutException {
            calls.add(orderRef + "/" + cents);
            if (timeout) {
                throw new LegacyTimeoutException("no answer in 3s");
            }
            return reply;
        }
    }

    private static Charge charge(String id, String amount) {
        return new Charge(id, new BigDecimal(amount));
    }

    @Test
    void adapterConvertsUnitsAndNaming() {
        RecordingGateway gw = new RecordingGateway("00:AUTH42", false);
        Outcome out = new LegacyGatewayAdapter(gw).charge(charge("ord-7", "19.99"));
        assertEquals(new Outcome.Approved("AUTH42"), out);
        assertEquals(List.of("ORD-7/1999"), gw.calls);
    }

    @Test
    void wholeAmountsKeepTheirCents() {
        RecordingGateway gw = new RecordingGateway("00:X", false);
        new LegacyGatewayAdapter(gw).charge(charge("a", "5"));
        new LegacyGatewayAdapter(gw).charge(charge("b", "0.29"));
        assertEquals(List.of("A/500", "B/29"), gw.calls);
    }

    @ParameterizedTest
    @CsvSource({"05:DO_NOT_HONOR,DO_NOT_HONOR", "51:NO_FUNDS,NO_FUNDS"})
    void declineCodesBecomeDeclined(String reply, String reason) {
        Outcome out = new LegacyGatewayAdapter(new RecordingGateway(reply, false)).charge(charge("a", "1.00"));
        assertEquals(new Outcome.Declined(reason), out);
    }

    @Test
    void timeoutAndUnknownRepliesAreUnavailableNotDeclined() {
        Outcome t = new LegacyGatewayAdapter(new RecordingGateway(null, true)).charge(charge("a", "1.00"));
        assertTrue(t instanceof Outcome.Unavailable u && u.detail().contains("timeout"));
        for (String reply : new String[] {null, "", "garbage", "99:WHAT", "0:short"}) {
            Outcome o = LegacyGatewayAdapter.translate(reply);
            assertTrue(o instanceof Outcome.Unavailable, String.valueOf(reply));
        }
    }

    @Test
    void adapterRejectsInputsTheLegacyClientWouldMangle() {
        LegacyGatewayAdapter adapter = new LegacyGatewayAdapter(new RecordingGateway("00:X", false));
        assertThrows(IllegalArgumentException.class, () -> adapter.charge(charge("a", "1.005")));
        assertThrows(IllegalArgumentException.class, () -> adapter.charge(charge("1234567890123", "1.00")));
        assertThrows(IllegalArgumentException.class, () -> adapter.charge(charge("a", "99999999999999999999.00")));
    }

    @Test
    void floatingAdapterLosesACent() {
        RecordingGateway gw = new RecordingGateway("00:X", false);
        new FloatingAdapter(gw).charge(charge("a", "19.99"));
        assertEquals(List.of("a/1998"), gw.calls);
    }

    @Test
    void floatingAdapterTurnsTimeoutIntoDecline() {
        Outcome out = new FloatingAdapter(new RecordingGateway(null, true)).charge(charge("a", "1.00"));
        assertEquals(new Outcome.Declined("timeout"), out);
    }

    private static final class CountingShipping implements Shipping {
        int scheduled;

        @Override
        public String schedule(String orderId, String sku, int quantity) {
            scheduled++;
            return "SHIP-" + orderId;
        }
    }

    private static CheckoutFacade facade(InMemoryStock stock, PaymentPort port, CountingShipping ship) {
        return new CheckoutFacade(stock, port, ship);
    }

    @Test
    void happyPathReservesChargesAndShips() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 5);
        CountingShipping ship = new CountingShipping();
        CheckoutResult r = facade(stock, c -> new Outcome.Approved("R1"), ship)
                .placeOrder("o1", "pen", 2, new BigDecimal("4.00"));
        assertEquals(new CheckoutResult.Placed("R1", "SHIP-o1"), r);
        assertEquals(3, stock.available("pen"));
        assertEquals(1, ship.scheduled);
    }

    @Test
    void outOfStockNeverChargesCustomer() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 1);
        int[] charges = {0};
        CheckoutResult r = facade(stock, c -> {
            charges[0]++;
            return new Outcome.Approved("R");
        }, new CountingShipping()).placeOrder("o1", "pen", 2, new BigDecimal("4.00"));
        assertEquals(new CheckoutResult.OutOfStock("pen"), r);
        assertEquals(0, charges[0]);
        assertEquals(1, stock.available("pen"));
    }

    @Test
    void declineReleasesStock() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 5);
        CountingShipping ship = new CountingShipping();
        CheckoutResult r = facade(stock, c -> new Outcome.Declined("NO_FUNDS"), ship)
                .placeOrder("o1", "pen", 2, new BigDecimal("4.00"));
        assertEquals(new CheckoutResult.PaymentDeclined("NO_FUNDS"), r);
        assertEquals(5, stock.available("pen"));
        assertEquals(0, ship.scheduled);
    }

    @Test
    void unknownPaymentKeepsReservationForReconciliation() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 5);
        CountingShipping ship = new CountingShipping();
        CheckoutResult r = facade(stock, c -> new Outcome.Unavailable("timeout"), ship)
                .placeOrder("o1", "pen", 2, new BigDecimal("4.00"));
        assertEquals(new CheckoutResult.PaymentUnknown("timeout"), r);
        assertEquals(3, stock.available("pen"));
        assertEquals(0, ship.scheduled);
    }

    @Test
    void adapterContractViolationReleasesStockAndPropagates() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 5);
        PaymentPort bad = new LegacyGatewayAdapter(new RecordingGateway("00:X", false));
        assertThrows(IllegalArgumentException.class,
                () -> facade(stock, bad, new CountingShipping()).placeOrder("o1", "pen", 1, new BigDecimal("1.005")));
        assertEquals(5, stock.available("pen"));
    }

    @Test
    void facadeValidatesBeforeTouchingSubsystems() {
        InMemoryStock stock = new InMemoryStock();
        stock.put("pen", 5);
        CheckoutFacade f = facade(stock, c -> new Outcome.Approved("R"), new CountingShipping());
        assertThrows(IllegalArgumentException.class, () -> f.placeOrder("o1", "pen", 0, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> f.placeOrder("o1", "pen", 1, BigDecimal.ZERO));
        assertEquals(5, stock.available("pen"));
    }
}
