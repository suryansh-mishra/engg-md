package lld.m06.failureatomicityandexceptionguarantees;

/** Fault-injection seam: production code announces named points; tests decide which one fails. */
@FunctionalInterface
public interface Fault {

    Fault NONE = point -> { };

    void at(String point);

    static Fault failAt(String target) {
        return point -> {
            if (point.equals(target)) {
                throw new InjectedFailure(point);
            }
        };
    }

    /** Unchecked on purpose: it simulates any runtime failure (I/O, downstream error, bug) at that point. */
    final class InjectedFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InjectedFailure(String point) {
            super("injected failure at " + point);
        }
    }
}
