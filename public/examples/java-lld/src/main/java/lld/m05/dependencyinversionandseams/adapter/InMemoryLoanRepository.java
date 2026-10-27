package lld.m05.dependencyinversionandseams.adapter;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lld.m05.dependencyinversionandseams.Loan;
import lld.m05.dependencyinversionandseams.LoanRepository;

/**
 * In-memory adapter for {@link LoanRepository}. Thread safe: each operation is a single atomic
 * {@link ConcurrentHashMap} call. State lives in the instance, never in a static field.
 */
public final class InMemoryLoanRepository implements LoanRepository {
    private final ConcurrentHashMap<String, Loan> byBook = new ConcurrentHashMap<>();

    @Override
    public boolean saveIfAbsent(Loan loan) {
        return byBook.putIfAbsent(loan.bookId(), loan) == null;
    }

    @Override
    public Optional<Loan> find(String bookId) {
        return Optional.ofNullable(byBook.get(bookId));
    }

    @Override
    public Optional<Loan> remove(String bookId) {
        return Optional.ofNullable(byBook.remove(bookId));
    }
}
