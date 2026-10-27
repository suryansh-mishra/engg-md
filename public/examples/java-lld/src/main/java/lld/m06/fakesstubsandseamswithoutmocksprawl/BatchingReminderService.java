package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Version 2 is a pure refactor of {@link ReminderService}: same observable behaviour, different call pattern.
 * It sends everything first and records the successes in a second pass. Any test that scripts the exact order
 * of calls on collaborators breaks; a test that checks the resulting state does not.
 */
public final class BatchingReminderService extends ReminderService {

    public BatchingReminderService(InvoiceStore store, Mailer mailer, Clock clock) {
        super(store, mailer, clock);
    }

    @Override
    public int remindOverdue() {
        LocalDate today = LocalDate.now(clock);
        List<Invoice> delivered = new ArrayList<>();
        for (Invoice invoice : store.findOverdue(today)) {
            if (invoice.remindersSent() >= MAX_REMINDERS) {
                continue;
            }
            try {
                mailer.send(invoice.customerEmail(), "Invoice " + invoice.id() + " is overdue",
                        "Due " + invoice.dueDate());
                delivered.add(invoice);
            } catch (Mailer.MailFailure failed) {
                // not counted, not recorded
            }
        }
        delivered.forEach(i -> store.save(i.withReminderSent()));
        return delivered.size();
    }
}
