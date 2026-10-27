package lld.m05.bridgeandindependentvariation;

/** Illustrative single-message limit counted in Java chars; real SMS limits depend on the encoding. */
public final class SmsChannel implements Channel {
    public static final int MAX_CHARS = 160;

    @Override
    public String name() {
        return "sms";
    }

    @Override
    public Delivery deliver(Message m) {
        String full = m.recipient() + ": " + m.subject() + " - " + m.body();
        if (full.length() <= MAX_CHARS) {
            return new Delivery(name(), full, false);
        }
        return new Delivery(name(), full.substring(0, MAX_CHARS - 1) + "…", true);
    }
}
