package lld.m05.dependencyinversionandseams;

import java.util.Optional;

/**
 * Owned by the domain, shaped by what the domain needs, implemented elsewhere. The arrow of
 * source-code dependency points from the adapter to this interface, not the other way.
 */
public interface LoanRepository {
    /** @return true if stored; false if the book already has a loan (nothing is changed). */
    boolean saveIfAbsent(Loan loan);

    Optional<Loan> find(String bookId);

    /** @return the removed loan, or empty if the book was not on loan. */
    Optional<Loan> remove(String bookId);
}
