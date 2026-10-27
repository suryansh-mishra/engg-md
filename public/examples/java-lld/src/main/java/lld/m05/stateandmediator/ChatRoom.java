package lld.m05.stateandmediator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Mediator: peers talk to the room and the room decides who receives what. Registration is guarded by the
 * room's monitor; delivery runs on a snapshot taken under that monitor and outside it, so a participant may
 * call back into the room (reply, leave) without deadlock or ConcurrentModificationException. Re-entrant
 * posting is bounded by {@link #MAX_DEPTH} because two peers that answer each other would never stop.
 */
public final class ChatRoom {
    public static final int MAX_DEPTH = 8;

    public record Delivery(
            List<String> delivered, Map<String, RuntimeException> failed, Optional<String> vetoed) {
        public Delivery {
            delivered = List.copyOf(delivered);
            failed = Map.copyOf(failed);
        }
    }

    private final Map<String, Participant> members = new LinkedHashMap<>();
    private final List<MessagePolicy> policies;
    private final ThreadLocal<Integer> depth = ThreadLocal.withInitial(() -> 0);

    public ChatRoom(List<MessagePolicy> policies) {
        this.policies = List.copyOf(policies);
    }

    public synchronized void join(Participant participant) {
        Objects.requireNonNull(participant, "participant");
        if (members.putIfAbsent(participant.name(), participant) != null) {
            throw new IllegalArgumentException("name already in the room: " + participant.name());
        }
    }

    public synchronized void leave(String name) {
        members.remove(name);
    }

    /** Delivers to everyone except the sender. A failing receiver does not stop delivery to the others. */
    public Delivery post(String sender, String text) {
        return deliver(sender, text, null);
    }

    /** Delivers to one named member only. */
    public Delivery direct(String sender, String to, String text) {
        Objects.requireNonNull(to, "to");
        return deliver(sender, text, to);
    }

    private Delivery deliver(String sender, String text, String onlyTo) {
        List<Participant> snapshot;
        synchronized (this) {
            if (!members.containsKey(sender)) {
                throw new IllegalArgumentException("not in the room: " + sender);
            }
            snapshot = new ArrayList<>(members.values());
        }
        for (MessagePolicy policy : policies) {
            Optional<String> reason = policy.veto(sender, text);
            if (reason.isPresent()) {
                return new Delivery(List.of(), Map.of(), reason);
            }
        }
        if (depth.get() >= MAX_DEPTH) {
            throw new IllegalStateException("mediator re-entrancy limit of " + MAX_DEPTH + " reached");
        }
        depth.set(depth.get() + 1);
        try {
            List<String> delivered = new ArrayList<>();
            Map<String, RuntimeException> failed = new LinkedHashMap<>();
            for (Participant p : snapshot) {
                if (p.name().equals(sender) || (onlyTo != null && !p.name().equals(onlyTo))) {
                    continue;
                }
                try {
                    p.receive(sender, text);
                    delivered.add(p.name());
                } catch (RuntimeException e) {
                    failed.put(p.name(), e);
                }
            }
            return new Delivery(delivered, failed, Optional.empty());
        } finally {
            int remaining = depth.get() - 1;
            if (remaining == 0) {
                depth.remove();
            } else {
                depth.set(remaining);
            }
        }
    }
}
