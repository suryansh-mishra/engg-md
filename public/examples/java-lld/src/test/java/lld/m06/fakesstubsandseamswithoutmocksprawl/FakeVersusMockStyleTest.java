package lld.m06.fakesstubsandseamswithoutmocksprawl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

class FakeVersusMockStyleTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2025-06-10T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2025, 6, 10);

    private static Invoice invoice(String id, String email, LocalDate due, boolean paid, int sent) {
        return new Invoice(id, email, due, paid, sent);
    }

    private static List<Invoice> fixtures() {
        return List.of(
                invoice("i1", "a@example.test", TODAY.minusDays(5), false, 0),
                invoice("i2", "b@example.test", TODAY.minusDays(1), false, 2),
                invoice("i3", "c@example.test", TODAY.minusDays(9), true, 0),
                invoice("i4", "d@example.test", TODAY, false, 0),
                invoice("i5", "e@example.test", TODAY.minusDays(30), false, 3));
    }

    /** Hand-rolled "mock": records every interaction in order and returns canned data. */
    private static final class CallLog {
        final List<String> calls = new ArrayList<>();
    }

    private static final class ScriptedStore implements InvoiceStore {
        private final CallLog log;
        private final List<Invoice> canned;

        ScriptedStore(CallLog log, List<Invoice> canned) {
            this.log = log;
            this.canned = canned;
        }

        @Override
        public List<Invoice> findOverdue(LocalDate today) {
            log.calls.add("findOverdue");
            return canned;
        }

        @Override
        public void save(Invoice invoice) {
            log.calls.add("save:" + invoice.id());
        }
    }

    private static final class ScriptedMailer implements Mailer {
        private final CallLog log;

        ScriptedMailer(CallLog log) {
            this.log = log;
        }

        @Override
        public void send(String to, String subject, String body) {
            log.calls.add("send:" + to);
        }
    }

    private static List<String> interactionsOf(BiFunction<InvoiceStore, Mailer, ReminderService> factory) {
        CallLog log = new CallLog();
        List<Invoice> canned = List.of(fixtures().get(0), fixtures().get(1));
        factory.apply(new ScriptedStore(log, canned), new ScriptedMailer(log)).remindOverdue();
        return log.calls;
    }

    private static final List<String> SCRIPT = List.of(
            "findOverdue", "send:a@example.test", "save:i1", "send:b@example.test", "save:i2");

    @Test
    void interactionScriptPassesOnTheImplementationItWasWrittenAgainst() {
        assertEquals(SCRIPT, interactionsOf((s, m) -> new ReminderService(s, m, CLOCK)));
    }

    @Test
    void interactionScriptBreaksOnABehaviourPreservingRefactor() {
        List<String> actual = interactionsOf((s, m) -> new BatchingReminderService(s, m, CLOCK));
        assertNotEquals(SCRIPT, actual, "same outcome, different call order: the scripted test is now red");
        assertEquals(List.of("findOverdue", "send:a@example.test", "send:b@example.test", "save:i1", "save:i2"), actual);
    }

    private record Outcome(int sent, List<FakeMailer.Sent> mails, List<Integer> remindersAfter) {
    }

    private static Outcome runWithFakes(BiFunction<InvoiceStore, Mailer, ReminderService> factory, String failingEmail) {
        InMemoryInvoiceStore store = new InMemoryInvoiceStore(fixtures());
        FakeMailer mailer = new FakeMailer();
        if (failingEmail != null) {
            mailer.failFor(failingEmail);
        }
        int sent = factory.apply(store, mailer).remindOverdue();
        List<Integer> after = new ArrayList<>();
        for (String id : List.of("i1", "i2", "i3", "i4", "i5")) {
            after.add(store.get(id).remindersSent());
        }
        return new Outcome(sent, mailer.delivered(), after);
    }

    @Test
    void stateBasedTestWithFakesPassesOnBothImplementations() {
        for (BiFunction<InvoiceStore, Mailer, ReminderService> factory : List.<BiFunction<InvoiceStore, Mailer, ReminderService>>of(
                (s, m) -> new ReminderService(s, m, CLOCK), (s, m) -> new BatchingReminderService(s, m, CLOCK))) {
            Outcome outcome = runWithFakes(factory, null);
            assertEquals(2, outcome.sent());
            assertEquals(List.of(1, 3, 0, 0, 3), outcome.remindersAfter(),
                    "i1 and i2 reminded; paid i3, due-today i4 and capped i5 untouched");
            assertEquals(List.of("a@example.test", "b@example.test"),
                    outcome.mails().stream().map(FakeMailer.Sent::to).toList());
        }
    }

    @Test
    void aFailedSendIsNotRecordedAndDoesNotBlockTheOthers() {
        for (BiFunction<InvoiceStore, Mailer, ReminderService> factory : List.<BiFunction<InvoiceStore, Mailer, ReminderService>>of(
                (s, m) -> new ReminderService(s, m, CLOCK), (s, m) -> new BatchingReminderService(s, m, CLOCK))) {
            Outcome outcome = runWithFakes(factory, "a@example.test");
            assertEquals(1, outcome.sent());
            assertEquals(List.of(0, 3, 0, 0, 3), outcome.remindersAfter());
        }
    }

    /** A stub is enough for one narrow question: "what happens when the mailer throws?" */
    @Test
    void stubForASingleFailurePathNeedsNoRecordingAtAll() {
        Mailer alwaysFails = (to, subject, body) -> {
            throw new Mailer.MailFailure("down");
        };
        InMemoryInvoiceStore store = new InMemoryInvoiceStore(fixtures());
        assertEquals(0, new ReminderService(store, alwaysFails, CLOCK).remindOverdue());
        assertEquals(0, store.get("i1").remindersSent());
    }

    /** A real bug the scripted test cannot see because the store answer is canned and the date argument is ignored. */
    private static final class OffByOneService extends ReminderService {
        OffByOneService(InvoiceStore store, Mailer mailer, Clock clock) {
            super(store, mailer, clock);
        }

        @Override
        public int remindOverdue() {
            int sent = 0;
            for (Invoice invoice : store.findOverdue(LocalDate.now(clock).plusDays(1))) {
                if (invoice.remindersSent() < MAX_REMINDERS) {
                    mailer.send(invoice.customerEmail(), "overdue", "");
                    store.save(invoice.withReminderSent());
                    sent++;
                }
            }
            return sent;
        }
    }

    @Test
    void scriptedTestStaysGreenOnAnOffByOneDateBugWhileTheFakeBasedTestCatchesIt() {
        List<String> calls = interactionsOf((s, m) -> new OffByOneService(s, m, CLOCK));
        assertEquals("findOverdue", calls.get(0), "interaction test: still green, it never looks at the argument");
        InMemoryInvoiceStore store = new InMemoryInvoiceStore(fixtures());
        int sent = new OffByOneService(store, new FakeMailer(), CLOCK).remindOverdue();
        assertNotEquals(2, sent, "the fake implements 'overdue' for real, so the due-today invoice is wrongly reminded");
        assertTrue(store.get("i4").remindersSent() > 0);
    }
}
