package lld.cases.notifications;

import java.util.Objects;

/**
 * Runs the attempt loop for one message on one provider: send, and on a retryable failure pause with capped
 * exponential backoff and try again, up to the policy's attempt limit.
 *
 * <p>Outcome rules: a normal return from the sender is PROVIDER_ACCEPTED with the attempt count; a non-retryable
 * failure, an exhausted budget, an unexpected runtime exception, or an interrupt during backoff is FAILED with the
 * reason. An interrupt restores the thread's interrupt flag and stops retrying. Retries happen in memory only: a process
 * restart loses them.
 */
public final class Deliverer {
    private final ChannelSender sender;
    private final RetryPolicy policy;
    private final Pauser pauser;

    public Deliverer(ChannelSender sender, RetryPolicy policy, Pauser pauser) {
        this.sender = Objects.requireNonNull(sender, "sender");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.pauser = Objects.requireNonNull(pauser, "pauser");
    }

    public ChannelOutcome deliver(Message message) {
        long backoff = policy.initialBackoffNanos();
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                sender.send(message);
                return ChannelOutcome.accepted(message.channel(), attempt);
            } catch (SendException e) {
                if (!e.retryable()) {
                    return ChannelOutcome.failed(message.channel(), attempt, "permanent failure: " + e.getMessage());
                }
                if (attempt >= policy.maxAttempts()) {
                    return ChannelOutcome.failed(message.channel(), attempt,
                            "gave up after " + attempt + " attempts: " + e.getMessage());
                }
            } catch (RuntimeException e) {
                return ChannelOutcome.failed(message.channel(), attempt, "unexpected failure: " + e);
            }
            try {
                pauser.pause(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ChannelOutcome.failed(message.channel(), attempt, "interrupted during backoff");
            }
            backoff = policy.nextBackoff(backoff);
        }
    }
}
