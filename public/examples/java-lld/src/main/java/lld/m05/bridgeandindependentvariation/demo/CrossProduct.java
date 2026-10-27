package lld.m05.bridgeandindependentvariation.demo;

import java.util.List;

/**
 * Anti-example: one class per kind and channel pair. Two kinds and two channels already need four classes,
 * and each repeats the channel rules, so a fix applied to one copy can be missed in another.
 */
public final class CrossProduct {
    private CrossProduct() {}

    public static final class AlertEmail {
        public String send(String to, String system, String detail) {
            return "To: " + to + "\nSubject: ALERT " + system + "\n\n" + detail;
        }
    }

    public static final class AlertSms {
        public String send(String to, String system, String detail) {
            String full = to + ": ALERT " + system + " - " + detail;
            return full.length() <= 160 ? full : full.substring(0, 159) + "…";
        }
    }

    public static final class DigestEmail {
        public String send(String to, String title, List<String> items) {
            return "To: " + to + "\nSubject: Digest: " + title + " (" + items.size() + ")\n\n" + String.join("; ", items);
        }
    }

    /** The truncation fix was made in AlertSms and forgotten here. */
    public static final class DigestSms {
        public String send(String to, String title, List<String> items) {
            return to + ": Digest: " + title + " (" + items.size() + ") - " + String.join("; ", items);
        }
    }
}
