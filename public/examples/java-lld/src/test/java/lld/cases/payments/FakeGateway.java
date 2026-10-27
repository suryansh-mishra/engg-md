package lld.cases.payments;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Scripted gateway. Effects are idempotent per token, as the port requires: a repeated token returns the stored
 * outcome and does not add a second effect. {@code effects} counts distinct applied approvals, which is the number of
 * real charges, refunds and captures a merchant would see.
 */
final class FakeGateway implements PaymentGateway {
    enum Script { APPROVE, DECLINE, APPLY_THEN_TIMEOUT, LOSE_REQUEST, THROW_BEFORE_APPLY, THROW_AFTER_APPLY }

    private final Deque<Script> script = new ArrayDeque<>();
    private final Map<String, Outcome> applied = new HashMap<>();
    private final Map<String, GatewayRequest> requests = new HashMap<>();
    private final List<String> submittedTokens = new ArrayList<>();
    private boolean lookupAvailable = true;
    private int submitCalls;

    synchronized void enqueue(Script... steps) {
        script.addAll(List.of(steps));
    }

    synchronized void lookupAvailable(boolean available) {
        this.lookupAvailable = available;
    }

    synchronized int submitCalls() {
        return submitCalls;
    }

    synchronized int effects() {
        return (int) applied.values().stream().filter(outcome -> outcome instanceof Approved).count();
    }

    synchronized long appliedMinor(OperationKind kind) {
        return applied.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof Approved && requests.get(entry.getKey()).kind() == kind)
                .mapToLong(entry -> requests.get(entry.getKey()).amount().minor())
                .sum();
    }

    synchronized List<String> submittedTokens() {
        return List.copyOf(submittedTokens);
    }

    @Override
    public synchronized Outcome submit(GatewayRequest request) {
        submitCalls++;
        submittedTokens.add(request.token());
        Outcome known = applied.get(request.token());
        if (known != null) {
            return known;
        }
        Script step = script.isEmpty() ? Script.APPROVE : script.poll();
        switch (step) {
            case APPROVE -> {
                return apply(request, new Approved("ref-" + request.token()));
            }
            case DECLINE -> {
                return apply(request, new Declined("card declined"));
            }
            case APPLY_THEN_TIMEOUT -> {
                apply(request, new Approved("ref-" + request.token()));
                return new Unknown("timeout after send");
            }
            case LOSE_REQUEST -> {
                return new Unknown("timeout, request never arrived");
            }
            case THROW_BEFORE_APPLY -> throw new IllegalStateException("connection reset before send");
            case THROW_AFTER_APPLY -> {
                apply(request, new Approved("ref-" + request.token()));
                throw new IllegalStateException("connection reset after send");
            }
        }
        throw new AssertionError(step);
    }

    @Override
    public synchronized Lookup lookup(String token) {
        if (!lookupAvailable) {
            return new StillUnknown("status endpoint unavailable");
        }
        Outcome outcome = applied.get(token);
        return outcome == null ? new NeverReceived() : new Found(outcome);
    }

    private Outcome apply(GatewayRequest request, Outcome outcome) {
        applied.put(request.token(), outcome);
        requests.put(request.token(), request);
        return outcome;
    }
}
