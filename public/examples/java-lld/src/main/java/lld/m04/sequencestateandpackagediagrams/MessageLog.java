package lld.m04.sequencestateandpackagediagrams;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ordered record of messages between named participants, written by test doubles so a test can
 * compare real call order with the order drawn on a sequence diagram.
 *
 * <p>Thread safety: not thread-safe; intended for single-threaded flows.
 */
public final class MessageLog {

    public record Message(String from, String to, String name) {
        @Override
        public String toString() {
            return from + " -> " + to + " : " + name;
        }
    }

    private final List<Message> messages = new ArrayList<>();

    public void send(String from, String to, String name) {
        messages.add(new Message(from, to, name));
    }

    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }

    public List<String> lines() {
        return messages.stream().map(Message::toString).toList();
    }
}
