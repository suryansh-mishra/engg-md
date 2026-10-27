package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A fake mailer: records delivered messages and can be told which addresses fail. */
public final class FakeMailer implements Mailer {

    public record Sent(String to, String subject) {
    }

    private final List<Sent> delivered = new ArrayList<>();
    private final Set<String> failing = new HashSet<>();

    public void failFor(String address) {
        failing.add(address);
    }

    @Override
    public void send(String to, String subject, String body) {
        if (failing.contains(to)) {
            throw new MailFailure("rejected: " + to);
        }
        delivered.add(new Sent(to, subject));
    }

    public List<Sent> delivered() {
        return List.copyOf(delivered);
    }
}
