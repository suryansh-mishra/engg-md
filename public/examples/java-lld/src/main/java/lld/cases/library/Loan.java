package lld.cases.library;

import java.time.LocalDate;

/** An open or finished loan of one copy. Dates are calendar days in the library's zone. */
public record Loan(CopyId copy, MemberId member, LocalDate borrowedOn, LocalDate dueOn) {
    public Loan {
        if (copy == null || member == null || borrowedOn == null || dueOn == null) {
            throw new IllegalArgumentException("loan fields must not be null");
        }
        if (dueOn.isBefore(borrowedOn)) {
            throw new IllegalArgumentException("due date precedes borrow date");
        }
    }
}
