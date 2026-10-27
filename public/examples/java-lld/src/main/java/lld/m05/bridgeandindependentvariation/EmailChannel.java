package lld.m05.bridgeandindependentvariation;

public final class EmailChannel implements Channel {
    @Override
    public String name() {
        return "email";
    }

    @Override
    public Delivery deliver(Message m) {
        rejectLineBreaks("recipient", m.recipient());
        rejectLineBreaks("subject", m.subject());
        String wire = "To: " + m.recipient() + "\nSubject: " + m.subject() + "\n\n" + m.body();
        return new Delivery(name(), wire, false);
    }

    private static void rejectLineBreaks(String field, String value) {
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException(field + " must not contain a line break");
        }
    }
}
