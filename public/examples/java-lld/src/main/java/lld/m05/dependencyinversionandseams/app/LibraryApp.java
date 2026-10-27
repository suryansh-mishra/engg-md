package lld.m05.dependencyinversionandseams.app;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import lld.m05.dependencyinversionandseams.LoanService;
import lld.m05.dependencyinversionandseams.adapter.InMemoryLoanRepository;

/**
 * The composition root: the only class that knows which concrete parts exist. Everything else
 * receives its collaborators. Passing {@code --at=2025-03-01T09:00:00Z} swaps the system clock for
 * a fixed one, so the same program is reproducible.
 */
public final class LibraryApp {
    private LibraryApp() {
    }

    public static LoanService wire(Clock clock) {
        return new LoanService(clock, new InMemoryLoanRepository());
    }

    /** Runs one scripted scenario against whatever clock the caller chose. */
    public static String run(Clock clock) {
        LoanService service = wire(clock);
        StringBuilder out = new StringBuilder();
        out.append("due ").append(service.checkOut("b1", "asha").dueAt()).append('\n');
        out.append("fee ").append(service.giveBack("b1")).append('\n');
        return out.toString();
    }

    public static void main(String[] args) {
        Clock clock = Clock.systemUTC();
        for (String arg : args) {
            if (arg.startsWith("--at=")) {
                clock = Clock.fixed(Instant.parse(arg.substring("--at=".length())), ZoneOffset.UTC);
            }
        }
        System.out.print(run(clock));
    }
}
