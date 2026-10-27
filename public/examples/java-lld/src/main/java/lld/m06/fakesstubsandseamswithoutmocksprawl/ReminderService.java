package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * Reminds customers about overdue invoices, at most {@link #MAX_REMINDERS} times each. Version 1 handles one
 * invoice at a time: find, send, then record. A failed send for one invoice must not block the others, and must
 * not count as a reminder.
 */
public class ReminderService {

    public static final int MAX_REMINDERS = 3;

    protected final InvoiceStore store;
    protected final Mailer mailer;
    protected final Clock clock;

    public ReminderService(InvoiceStore store, Mailer mailer, Clock clock) {
        this.store = java.util.Objects.requireNonNull(store, "store");
        this.mailer = java.util.Objects.requireNonNull(mailer, "mailer");
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
    }

    /** Returns how many reminders were actually sent. */
    public int remindOverdue() {
        LocalDate today = LocalDate.now(clock);
        int sent = 0;
        for (Invoice invoice : store.findOverdue(today)) {
            if (invoice.remindersSent() >= MAX_REMINDERS) {
                continue;
            }
            try {
                mailer.send(invoice.customerEmail(), "Invoice " + invoice.id() + " is overdue",
                        "Due " + invoice.dueDate());
            } catch (Mailer.MailFailure failed) {
                continue;
            }
            store.save(invoice.withReminderSent());
            sent++;
        }
        return sent;
    }
}
