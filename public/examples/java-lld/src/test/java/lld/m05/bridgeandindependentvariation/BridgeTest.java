package lld.m05.bridgeandindependentvariation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import lld.m05.bridgeandindependentvariation.demo.CrossProduct;
import org.junit.jupiter.api.Test;

class BridgeTest {
    private static final Channel EMAIL = new EmailChannel();
    private static final Channel SMS = new SmsChannel();

    @Test
    void sameAlertRendersPerChannelRules() {
        Delivery email = new Alert(EMAIL, "db", "disk 91%").send("ops@example.com");
        Delivery sms = new Alert(SMS, "db", "disk 91%").send("+15550100");
        assertEquals("To: ops@example.com\nSubject: ALERT db\n\ndisk 91%", email.wire());
        assertEquals("+15550100: ALERT db - disk 91%", sms.wire());
        assertFalse(email.truncated());
        assertFalse(sms.truncated());
    }

    @Test
    void everyKindGetsEveryChannelsLimitsForFree() {
        String longText = "x".repeat(400);
        List<Notification> kinds = List.of(
                new Alert(SMS, "db", longText),
                new Digest(SMS, "ops", List.of(longText)),
                new Receipt(SMS, longText, new BigDecimal("4")));
        for (Notification n : kinds) {
            Delivery d = n.send("+1555");
            assertEquals(SmsChannel.MAX_CHARS, d.wire().length());
            assertTrue(d.truncated());
            assertTrue(d.wire().endsWith("…"));
        }
    }

    @Test
    void crossProductCopiesDriftApart() {
        String longText = "x".repeat(400);
        String alert = new CrossProduct.AlertSms().send("+1555", "db", longText);
        String digest = new CrossProduct.DigestSms().send("+1555", "ops", List.of(longText));
        assertEquals(160, alert.length());
        assertTrue(digest.length() > 400);
    }

    @Test
    void newChannelWorksWithExistingKindsWithoutEditingThem() {
        Channel json = new Channel() {
            @Override
            public String name() {
                return "json";
            }

            @Override
            public Delivery deliver(Message m) {
                return new Delivery(name(), "{\"to\":\"" + m.recipient() + "\",\"subject\":\"" + m.subject() + "\"}", false);
            }
        };
        assertEquals("{\"to\":\"u\",\"subject\":\"Receipt o1\"}",
                new Receipt(json, "o1", new BigDecimal("12.5")).send("u").wire());
        assertEquals("json", new Digest(json, "t", List.of("a")).send("u").channel());
    }

    @Test
    void receiptShowsTwoDecimalsAndRejectsSubCentTotals() {
        assertEquals("To: u\nSubject: Receipt o1\n\nTotal paid: 12.50",
                new Receipt(EMAIL, "o1", new BigDecimal("12.5")).send("u").wire());
        assertThrows(ArithmeticException.class, () -> new Receipt(EMAIL, "o1", new BigDecimal("1.005")));
    }

    @Test
    void emailRefusesHeaderInjection() {
        assertThrows(IllegalArgumentException.class,
                () -> new Alert(EMAIL, "db\nBcc: attacker@example.com", "x").send("ops@example.com"));
        assertThrows(IllegalArgumentException.class, () -> new Alert(EMAIL, "db", "x").send("a@b\r\nBcc: c@d"));
    }

    @Test
    void digestCopiesItemsAndBoundsTheirNumber() {
        java.util.ArrayList<String> items = new java.util.ArrayList<>(List.of("a", "b"));
        Digest d = new Digest(EMAIL, "t", items);
        items.add("c");
        assertTrue(d.send("u").wire().contains("(2)"));
        assertThrows(IllegalArgumentException.class,
                () -> new Digest(EMAIL, "t", Collections.nCopies(Digest.MAX_ITEMS + 1, "x")));
        assertEquals(Digest.MAX_ITEMS,
                new Digest(EMAIL, "t", Collections.nCopies(Digest.MAX_ITEMS, "x")).send("u").wire().split("; ").length);
    }

    @Test
    void abstractionRejectsMissingChannelAndRecipient() {
        assertThrows(NullPointerException.class, () -> new Alert(null, "db", "x"));
        assertThrows(IllegalArgumentException.class, () -> new Alert(SMS, "db", "x").send(" "));
    }
}
