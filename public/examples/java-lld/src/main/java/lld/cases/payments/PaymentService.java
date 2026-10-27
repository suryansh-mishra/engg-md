package lld.cases.payments;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Payment state machine with idempotency keys, a balanced ledger, and explicit handling of unknown gateway outcomes.
 *
 * <p>Each operation gets a stable gateway token when it is first recorded. A retry with the same idempotency key never
 * mints a new token: an in-doubt operation is first looked up at the gateway and only re-sent, with the same token, if
 * the gateway has positively never seen it. That is what prevents a blind retry from charging twice.
 *
 * <p>Thread safety: thread-safe. One lock per payment serialises that payment's commands, including the gateway call,
 * on purpose: two concurrent commands on one payment must not both pass the legality check. Different payments never
 * contend. The idempotency table is a concurrent map. State is in memory only; a crash between a gateway approval and
 * the local update is the database and outbox boundary this class does not solve.
 */
public final class PaymentService {
    private static final int MAX_KEY_LENGTH = 255;

    private static final class OpState {
        final String key;
        final OperationKind kind;
        final Money amount;
        final String token;
        OperationStatus status = OperationStatus.IN_DOUBT;
        String providerRef;
        String detail = "not yet sent";

        OpState(String key, OperationKind kind, Money amount, String token) {
            this.key = key;
            this.kind = kind;
            this.amount = amount;
            this.token = token;
        }

        Operation snapshot() {
            return new Operation(key, kind, amount, token, status, providerRef, detail);
        }
    }

    private static final class PaymentState {
        final PaymentId id;
        final ReentrantLock lock = new ReentrantLock();
        final List<OpState> operations = new ArrayList<>();
        PaymentStatus status = PaymentStatus.NEW;
        Money authorized;
        Money captured;
        Money refunded;
        String authorizationRef;

        PaymentState(PaymentId id, Money zero) {
            this.id = id;
            this.authorized = zero;
            this.captured = zero;
            this.refunded = zero;
        }

        OpState inDoubt() {
            for (OpState op : operations) {
                if (op.status == OperationStatus.IN_DOUBT) {
                    return op;
                }
            }
            return null;
        }

        OpState byKey(String key) {
            for (OpState op : operations) {
                if (op.key.equals(key)) {
                    return op;
                }
            }
            return null;
        }

        Payment snapshot() {
            return new Payment(id, status, authorized, captured, refunded, inDoubt() != null);
        }
    }

    private record IdempotencyEntry(String fingerprint, PaymentId payment) { }

    private final PaymentGateway gateway;
    private final Ledger ledger;
    private final ConcurrentMap<PaymentId, PaymentState> payments = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, IdempotencyEntry> keys = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    public PaymentService(PaymentGateway gateway, Ledger ledger) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    /** Creates a payment and asks the gateway to authorize it. A repeated key returns the first request's outcome. */
    public PaymentResult authorize(String key, Money amount) {
        requireKey(key);
        requirePositive(amount);
        String fingerprint = fingerprint(OperationKind.AUTHORIZE, null, amount);
        PaymentState fresh = new PaymentState(new PaymentId(ids.incrementAndGet()), Money.zero(ledger.currency()));
        IdempotencyEntry prior;
        fresh.lock.lock();
        try {
            payments.put(fresh.id, fresh);
            prior = keys.putIfAbsent(key, new IdempotencyEntry(fingerprint, fresh.id));
            if (prior == null) {
                OpState op = record(fresh, key, OperationKind.AUTHORIZE, amount);
                submit(fresh, op);
                return new PaymentResult(fresh.snapshot(), op.snapshot(), false);
            }
            payments.remove(fresh.id);
        } finally {
            fresh.lock.unlock();
        }
        return replay(find(prior.payment()), key, prior, fingerprint);
    }

    public PaymentResult capture(String key, PaymentId id, Money amount) {
        return command(key, id, OperationKind.CAPTURE, amount);
    }

    public PaymentResult refund(String key, PaymentId id, Money amount) {
        return command(key, id, OperationKind.REFUND, amount);
    }

    /** Asks the gateway about the payment's in-doubt operation and applies a definite answer. */
    public PaymentResult resolve(PaymentId id) {
        PaymentState payment = find(id);
        payment.lock.lock();
        try {
            OpState op = payment.inDoubt();
            if (op == null) {
                throw new IllegalPaymentStateException(id, payment.status, "resolve (nothing in doubt on)");
            }
            settle(payment, op);
            return new PaymentResult(payment.snapshot(), op.snapshot(), false);
        } finally {
            payment.lock.unlock();
        }
    }

    public Optional<Payment> payment(PaymentId id) {
        PaymentState payment = payments.get(id);
        if (payment == null) {
            return Optional.empty();
        }
        payment.lock.lock();
        try {
            return Optional.of(payment.snapshot());
        } finally {
            payment.lock.unlock();
        }
    }

    public List<Operation> operations(PaymentId id) {
        PaymentState payment = find(id);
        payment.lock.lock();
        try {
            return payment.operations.stream().map(OpState::snapshot).toList();
        } finally {
            payment.lock.unlock();
        }
    }

    private PaymentResult command(String key, PaymentId id, OperationKind kind, Money amount) {
        requireKey(key);
        Objects.requireNonNull(id, "id");
        requirePositive(amount);
        String fingerprint = fingerprint(kind, id, amount);
        PaymentState payment = find(id);
        payment.lock.lock();
        try {
            IdempotencyEntry existing = keys.get(key);
            if (existing != null) {
                return replay(payment, key, existing, fingerprint);
            }
            OpState blocking = payment.inDoubt();
            if (blocking != null) {
                throw new OperationInDoubtException(id, blocking.key);
            }
            checkLegal(payment, kind, amount);
            IdempotencyEntry prior = keys.putIfAbsent(key, new IdempotencyEntry(fingerprint, id));
            if (prior != null) {
                throw new IdempotencyConflictException(key);
            }
            OpState op = record(payment, key, kind, amount);
            submit(payment, op);
            return new PaymentResult(payment.snapshot(), op.snapshot(), false);
        } finally {
            payment.lock.unlock();
        }
    }

    /** Same key, same fingerprint: return the recorded outcome, first trying to settle it if it is still in doubt. */
    private PaymentResult replay(PaymentState payment, String key, IdempotencyEntry entry, String fingerprint) {
        if (!entry.fingerprint().equals(fingerprint)) {
            throw new IdempotencyConflictException(key);
        }
        payment.lock.lock();
        try {
            OpState op = payment.byKey(key);
            if (op.status == OperationStatus.IN_DOUBT) {
                settle(payment, op);
            }
            return new PaymentResult(payment.snapshot(), op.snapshot(), true);
        } finally {
            payment.lock.unlock();
        }
    }

    private void checkLegal(PaymentState payment, OperationKind kind, Money amount) {
        if (!amount.currency().equals(ledger.currency())) {
            throw new IllegalArgumentException("only " + ledger.currency() + " is supported");
        }
        switch (kind) {
            case CAPTURE -> {
                if (payment.status != PaymentStatus.AUTHORIZED) {
                    throw new IllegalPaymentStateException(payment.id, payment.status, "capture");
                }
                if (amount.compareTo(payment.authorized) > 0) {
                    throw new IllegalArgumentException("capture exceeds authorized amount");
                }
            }
            case REFUND -> {
                if (payment.status != PaymentStatus.CAPTURED) {
                    throw new IllegalPaymentStateException(payment.id, payment.status, "refund");
                }
                if (payment.refunded.plus(amount).compareTo(payment.captured) > 0) {
                    throw new IllegalArgumentException("refund exceeds captured amount");
                }
            }
            default -> throw new IllegalStateException("unexpected " + kind);
        }
    }

    /** Records the intent and its stable token before any gateway call, so a lost response never loses the token. */
    private OpState record(PaymentState payment, String key, OperationKind kind, Money amount) {
        String token = "pay-" + payment.id.value() + "-op-" + (payment.operations.size() + 1);
        OpState op = new OpState(key, kind, amount, token);
        payment.operations.add(op);
        return op;
    }

    private void submit(PaymentState payment, OpState op) {
        PaymentGateway.Outcome outcome;
        try {
            outcome = gateway.submit(
                    new PaymentGateway.GatewayRequest(op.token, op.kind, payment.authorizationRef, op.amount));
        } catch (RuntimeException failure) {
            outcome = new PaymentGateway.Unknown("gateway call failed: " + failure);
        }
        apply(payment, op, outcome);
    }

    private void settle(PaymentState payment, OpState op) {
        PaymentGateway.Lookup lookup;
        try {
            lookup = gateway.lookup(op.token);
        } catch (RuntimeException failure) {
            lookup = new PaymentGateway.StillUnknown("lookup failed: " + failure);
        }
        switch (lookup) {
            case PaymentGateway.Found found -> apply(payment, op, found.outcome());
            case PaymentGateway.NeverReceived never -> submit(payment, op);
            case PaymentGateway.StillUnknown unknown -> op.detail = unknown.detail();
        }
    }

    private void apply(PaymentState payment, OpState op, PaymentGateway.Outcome outcome) {
        switch (outcome) {
            case PaymentGateway.Approved approved -> {
                op.status = OperationStatus.APPROVED;
                op.providerRef = approved.providerRef();
                op.detail = "approved";
                onApproved(payment, op);
            }
            case PaymentGateway.Declined declined -> {
                op.status = OperationStatus.DECLINED;
                op.detail = declined.reason();
                if (op.kind == OperationKind.AUTHORIZE) {
                    payment.status = PaymentStatus.DECLINED;
                }
            }
            case PaymentGateway.Unknown unknown -> {
                op.status = OperationStatus.IN_DOUBT;
                op.detail = unknown.detail();
            }
        }
    }

    private void onApproved(PaymentState payment, OpState op) {
        switch (op.kind) {
            case AUTHORIZE -> {
                payment.status = PaymentStatus.AUTHORIZED;
                payment.authorized = op.amount;
                payment.authorizationRef = op.providerRef;
            }
            case CAPTURE -> {
                payment.status = PaymentStatus.CAPTURED;
                payment.captured = op.amount;
                ledger.append(new JournalEntry(payment.id, "capture " + op.token, List.of(
                        new Posting(Account.PROCESSOR_CLEARING, Side.DEBIT, op.amount),
                        new Posting(Account.MERCHANT_REVENUE, Side.CREDIT, op.amount))));
            }
            case REFUND -> {
                payment.refunded = payment.refunded.plus(op.amount);
                if (payment.refunded.equals(payment.captured)) {
                    payment.status = PaymentStatus.REFUNDED;
                }
                ledger.append(new JournalEntry(payment.id, "refund " + op.token, List.of(
                        new Posting(Account.REFUNDS, Side.DEBIT, op.amount),
                        new Posting(Account.PROCESSOR_CLEARING, Side.CREDIT, op.amount))));
            }
        }
    }

    private PaymentState find(PaymentId id) {
        PaymentState payment = payments.get(id);
        if (payment == null) {
            throw new UnknownPaymentException(id);
        }
        return payment;
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("idempotency key must be 1.." + MAX_KEY_LENGTH + " non-blank characters");
        }
    }

    private static void requirePositive(Money amount) {
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }

    /** Hash of everything that defines the request, so a reused key with a different payload is detectable. */
    private static String fingerprint(OperationKind kind, PaymentId id, Money amount) {
        String canonical = kind + "|" + (id == null ? "-" : id.value()) + "|" + amount.currency().getCurrencyCode()
                + "|" + amount.minor();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required on every Java platform", impossible);
        }
    }
}
