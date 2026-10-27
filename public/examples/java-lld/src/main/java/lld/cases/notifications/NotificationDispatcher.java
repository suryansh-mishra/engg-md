package lld.cases.notifications;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Fans one request out to the recipient's enabled channels, each on its own bounded lane, with at-least-once sends and
 * visible per-channel outcomes.
 *
 * <p>Admission (one lock, no foreign calls inside): reject a duplicate id; take one permit on every lane the request
 * needs, all or none; make room in the bounded dedupe table; record; enqueue. A lane's permit count is
 * {@code workers + queue}, held from admission until the outcome is recorded, so a slow channel exhausts only its own
 * permits and the all-or-nothing rule prevents a half-admitted request. The executor queue is sized to the permit count,
 * so it can never reject an admitted task.
 *
 * <p>Guarantees: one thread-safe dedupe decision per id while the id is tracked; each channel's {@link Deliverer} gets
 * a stable idempotency key; every outcome is recorded and passed to the listener; threads are bounded at
 * {@code workersPerChannel * channels}. Limits: the dedupe table is bounded, so an evicted id can be sent again;
 * retries and records are in memory and vanish on restart; PROVIDER_ACCEPTED is not delivery; an attempt whose reply
 * was lost is retried and can duplicate unless the provider honors the idempotency key.
 */
public final class NotificationDispatcher implements AutoCloseable {
    private static final class Lane {
        final ThreadPoolExecutor executor;
        final Semaphore permits;
        final Deliverer deliverer;

        Lane(Channel channel, DispatcherConfig config, Deliverer deliverer) {
            int capacity = config.workersPerChannel() + config.queuePerChannel();
            this.permits = new Semaphore(capacity);
            this.deliverer = deliverer;
            AtomicInteger counter = new AtomicInteger();
            ThreadFactory threads = task -> {
                Thread thread = new Thread(task, "notify-" + channel.name().toLowerCase() + "-" + counter.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            };
            this.executor = new ThreadPoolExecutor(config.workersPerChannel(), config.workersPerChannel(), 0L,
                    TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity), threads);
            this.executor.prestartAllCoreThreads();
        }
    }

    private final RecipientDirectory directory;
    private final Map<Channel, Lane> lanes = new EnumMap<>(Channel.class);
    private final int maxTracked;
    private final DispatchListener listener;
    private final ReentrantLock admission = new ReentrantLock();
    private final LinkedHashMap<String, TrackedNotification> tracked = new LinkedHashMap<>();
    private boolean closed;

    public NotificationDispatcher(RecipientDirectory directory, Map<Channel, ChannelSender> senders,
                                  DispatcherConfig config, Pauser pauser, DispatchListener listener) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.maxTracked = config.maxTrackedIds();
        this.listener = Objects.requireNonNull(listener, "listener");
        senders.forEach((channel, sender) ->
                lanes.put(channel, new Lane(channel, config, new Deliverer(sender, config.retry(), pauser))));
    }

    /**
     * Admits a notification. Everything that can fail on bad input (unknown recipient, bad template) happens before
     * any state changes.
     *
     * @throws IllegalArgumentException if the template cannot be rendered from the parameters
     * @throws IllegalStateException if the dispatcher is closed
     */
    public Admission submit(NotificationRequest request) {
        Objects.requireNonNull(request, "request");
        Recipient recipient = directory.find(request.recipientId()).orElse(null);
        if (recipient == null) {
            return Admission.UNKNOWN_RECIPIENT;
        }
        boolean muted = recipient.mutedCategories().contains(request.category());
        String body = Template.render(request.template(), request.params());
        Map<Channel, ChannelOutcome> skipped = new EnumMap<>(Channel.class);
        Map<Channel, Message> toSend = new EnumMap<>(Channel.class);
        for (Channel channel : Channel.values()) {
            String address = recipient.addresses().get(channel);
            if (muted || address == null || !recipient.enabled().contains(channel) || !lanes.containsKey(channel)) {
                skipped.put(channel, ChannelOutcome.skipped(channel));
                continue;
            }
            toSend.put(channel, new Message(request.id(), channel, address, body,
                    request.id() + ":" + channel.name().toLowerCase()));
        }
        admission.lock();
        try {
            if (closed) {
                throw new IllegalStateException("dispatcher is closed");
            }
            if (tracked.containsKey(request.id())) {
                return Admission.DUPLICATE;
            }
            List<Channel> acquired = new ArrayList<>();
            for (Channel channel : toSend.keySet()) {
                if (lanes.get(channel).permits.tryAcquire()) {
                    acquired.add(channel);
                } else {
                    releaseAll(acquired);
                    return Admission.REJECTED_BUSY;
                }
            }
            if (tracked.size() >= maxTracked && !evictEldestTerminal()) {
                releaseAll(acquired);
                return Admission.REJECTED_TRACKING_FULL;
            }
            TrackedNotification record = new TrackedNotification(request.id(), skipped, toSend.keySet());
            tracked.put(request.id(), record);
            if (toSend.isEmpty()) {
                return Admission.SUPPRESSED;
            }
            toSend.forEach((channel, message) -> {
                Lane lane = lanes.get(channel);
                lane.executor.execute(() -> run(record, lane, message));
            });
            return Admission.ACCEPTED;
        } finally {
            admission.unlock();
        }
    }

    public Optional<NotificationStatus> status(String notificationId) {
        TrackedNotification record;
        admission.lock();
        try {
            record = tracked.get(notificationId);
        } finally {
            admission.unlock();
        }
        return Optional.ofNullable(record).map(TrackedNotification::snapshot);
    }

    /** Stops admitting, lets queued and running sends finish (bounded wait), then interrupts stragglers. */
    @Override
    public void close() {
        admission.lock();
        try {
            closed = true;
        } finally {
            admission.unlock();
        }
        lanes.values().forEach(lane -> lane.executor.shutdown());
        try {
            for (Lane lane : lanes.values()) {
                if (!lane.executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    lane.executor.shutdownNow();
                }
            }
        } catch (InterruptedException e) {
            lanes.values().forEach(lane -> lane.executor.shutdownNow());
            Thread.currentThread().interrupt();
        }
    }

    private void run(TrackedNotification record, Lane lane, Message message) {
        ChannelOutcome outcome;
        Throwable fatal = null;
        try {
            outcome = lane.deliverer.deliver(message);
        } catch (Throwable t) {
            outcome = ChannelOutcome.failed(message.channel(), 1, "unexpected failure: " + t);
            if (t instanceof Error) {
                fatal = t;
            }
        }
        record.complete(outcome);
        lane.permits.release();
        listener.onOutcome(message.notificationId(), outcome);
        if (fatal instanceof Error error) {
            throw error;
        }
    }

    /** Called with {@code admission} held. Only a finished notification may be forgotten. */
    private boolean evictEldestTerminal() {
        Iterator<Map.Entry<String, TrackedNotification>> iterator = tracked.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, TrackedNotification> eldest = iterator.next();
            if (eldest.getValue().isTerminal()) {
                iterator.remove();
                return true;
            }
        }
        return false;
    }

    private void releaseAll(List<Channel> channels) {
        channels.forEach(channel -> lanes.get(channel).permits.release());
    }
}
