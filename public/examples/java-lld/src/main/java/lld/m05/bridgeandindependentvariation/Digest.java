package lld.m05.bridgeandindependentvariation;

import java.util.List;
import java.util.Objects;

public final class Digest extends Notification {
    public static final int MAX_ITEMS = 50;
    private final String title;
    private final List<String> items;

    public Digest(Channel channel, String title, List<String> items) {
        super(channel);
        this.title = Objects.requireNonNull(title, "title");
        this.items = List.copyOf(items);
        if (this.items.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("a digest holds at most " + MAX_ITEMS + " items");
        }
    }

    @Override
    protected String subject() {
        return "Digest: " + title + " (" + items.size() + ")";
    }

    @Override
    protected String body() {
        return String.join("; ", items);
    }
}
