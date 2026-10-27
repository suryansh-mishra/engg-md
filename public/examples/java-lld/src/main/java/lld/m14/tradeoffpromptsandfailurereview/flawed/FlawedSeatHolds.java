package lld.m14.tradeoffpromptsandfailurereview.flawed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DESIGN UNDER REVIEW. This class is deliberately flawed: it holds seven seeded defects for the
 * G7 design-review exercise. Do not copy it. Each defect has a test in
 * {@code TradeoffPromptsAndFailureReviewTest} that shows it, and {@link ReviewedSeatHolds} is the
 * corrected version.
 *
 * <p>Scenario: a venue lets a customer hold a seat for a limited time, then confirm it by paying.
 * Callers are several request threads.
 */
public class FlawedSeatHolds {

    public interface PaymentGateway {
        void charge(String user, double amount) throws Exception;
    }

    public static final class Hold {
        private final String seat;
        private final String user;
        private final long expiresAtMillis;

        public Hold(String seat, String user, long expiresAtMillis) {
            this.seat = seat;
            this.user = user;
            this.expiresAtMillis = expiresAtMillis;
        }

        public String seat() {
            return seat;
        }

        public String user() {
            return user;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Hold h && seat.equals(h.seat) && user.equals(h.user);
        }

        @Override
        public int hashCode() {
            return seat.hashCode() * 31 + user.hashCode() + Long.hashCode(expiresAtMillis);
        }
    }

    private static final class Seat {
        boolean held;
        boolean sold;
    }

    private final Map<String, Hold> holds;
    private final Map<String, Seat> seats = new HashMap<>();
    private final Map<String, Double> prices = new HashMap<>();
    private final List<String> audit = new ArrayList<>();
    private final PaymentGateway gateway;

    public FlawedSeatHolds(PaymentGateway gateway, Map<String, Hold> holdsMap) {
        this.gateway = gateway;
        this.holds = holdsMap;
    }

    public FlawedSeatHolds(PaymentGateway gateway) {
        this(gateway, new ConcurrentHashMap<>());
    }

    public void addSeat(String seatId, double price) {
        seats.put(seatId, new Seat());
        prices.put(seatId, price);
    }

    public boolean hold(String seatId, String user, long ttlMillis) {
        if (!holds.containsKey(seatId)) {
            holds.put(seatId, new Hold(seatId, user, System.currentTimeMillis() + ttlMillis));
            seats.get(seatId).held = true;
            audit.add("hold " + seatId + " by " + user);
            return true;
        }
        return false;
    }

    public boolean confirm(String seatId, String user) {
        Hold hold = holds.get(seatId);
        if (hold == null || !hold.user().equals(user)) {
            return false;
        }
        try {
            gateway.charge(user, prices.get(seatId));
        } catch (Exception e) {
            System.err.println("payment problem: " + e.getMessage());
        }
        seats.get(seatId).sold = true;
        audit.add("confirm " + seatId + " by " + user);
        return true;
    }

    public void sweepExpired() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Hold> e : new ArrayList<>(holds.entrySet())) {
            if (e.getValue().expiresAtMillis <= now) {
                holds.remove(e.getKey());
                seats.get(e.getKey()).held = false;
            }
        }
    }

    public boolean isSold(String seatId) {
        return seats.get(seatId).sold;
    }

    public double totalPrice(List<String> seatIds) {
        double total = 0;
        for (String id : seatIds) {
            total += prices.get(id);
        }
        return total;
    }

    public List<String> auditLog() {
        return audit;
    }
}
