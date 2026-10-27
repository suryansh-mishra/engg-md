package lld.cases.notifications;

import java.util.Map;

/**
 * One logical notification. {@code id} is the caller-chosen deduplication key: submitting the same id again is a
 * duplicate no matter what else differs. {@code template} uses {@code {name}} placeholders filled from {@code params}.
 */
public record NotificationRequest(String id, String recipientId, String category, String template,
                                  Map<String, String> params) {
    public NotificationRequest {
        if (id == null || id.isBlank() || recipientId == null || recipientId.isBlank()
                || category == null || category.isBlank() || template == null) {
            throw new IllegalArgumentException("id, recipientId, category and template are required");
        }
        params = Map.copyOf(params);
    }
}
