package lld.cases.notifications;

/**
 * What a provider receives. {@code idempotencyKey} is stable across every attempt for this notification and channel
 * (notification id + channel), so a provider that honors it can suppress duplicates caused by our retries.
 */
public record Message(String notificationId, Channel channel, String address, String body, String idempotencyKey) {
}
