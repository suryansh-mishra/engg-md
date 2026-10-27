package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.time.LocalDate;

/** An invoice as the reminder feature sees it. Immutable. */
public record Invoice(String id, String customerEmail, LocalDate dueDate, boolean paid, int remindersSent) {

    public Invoice withReminderSent() {
        return new Invoice(id, customerEmail, dueDate, paid, remindersSent + 1);
    }
}
