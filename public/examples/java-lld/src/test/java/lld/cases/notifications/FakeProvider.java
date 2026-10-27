package lld.cases.notifications;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Scripted provider for one channel. {@code userDeliveries} counts messages a person would actually receive: with
 * {@code honorsIdempotencyKey} a repeated key is delivered once, without it every accepted request is delivered.
 */
final class FakeProvider implements ChannelSender {
    enum Step { OK, RETRYABLE_FAILURE, PERMANENT_FAILURE, ACCEPT_THEN_RETRYABLE_FAILURE, RUNTIME_FAILURE, BLOCK }

    private final Deque<Step> script = new ArrayDeque<>();
    private final List<Message> attempts = new ArrayList<>();
    private final Set<String> deliveredKeys = new HashSet<>();
    private final boolean honorsIdempotencyKey;
    private final CountDownLatch blockStarted = new CountDownLatch(1);
    private final CountDownLatch blockRelease = new CountDownLatch(1);
    private final Set<String> threadNames = new HashSet<>();
    private int userDeliveries;

    FakeProvider(boolean honorsIdempotencyKey) {
        this.honorsIdempotencyKey = honorsIdempotencyKey;
    }

    synchronized FakeProvider script(Step... steps) {
        script.addAll(List.of(steps));
        return this;
    }

    @Override
    public void send(Message message) throws SendException {
        Step step;
        synchronized (this) {
            attempts.add(message);
            threadNames.add(Thread.currentThread().getName());
            step = script.isEmpty() ? Step.OK : script.poll();
        }
        switch (step) {
            case OK -> deliver(message);
            case RETRYABLE_FAILURE -> throw new SendException("provider unavailable", true);
            case PERMANENT_FAILURE -> throw new SendException("invalid address", false);
            case ACCEPT_THEN_RETRYABLE_FAILURE -> {
                deliver(message);
                throw new SendException("reply lost after accept", true);
            }
            case RUNTIME_FAILURE -> throw new IllegalStateException("provider client bug");
            case BLOCK -> {
                blockStarted.countDown();
                try {
                    if (!blockRelease.await(30, TimeUnit.SECONDS)) {
                        throw new AssertionError("block was never released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SendException("interrupted", false, e);
                }
                deliver(message);
            }
        }
    }

    private synchronized void deliver(Message message) {
        if (!honorsIdempotencyKey || deliveredKeys.add(message.idempotencyKey())) {
            userDeliveries++;
        }
    }

    void awaitBlocked() throws InterruptedException {
        if (!blockStarted.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("no send reached the provider");
        }
    }

    void release() {
        blockRelease.countDown();
    }

    synchronized int attemptCount() {
        return attempts.size();
    }

    synchronized List<Message> attempts() {
        return List.copyOf(attempts);
    }

    synchronized Set<String> threadNames() {
        return Set.copyOf(threadNames);
    }

    synchronized int userDeliveries() {
        return userDeliveries;
    }
}
