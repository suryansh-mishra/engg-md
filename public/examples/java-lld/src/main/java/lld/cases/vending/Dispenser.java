package lld.cases.vending;

/**
 * Port to the motor and drop sensor. The two checked exceptions encode what the hardware actually
 * knows: {@link DispenseFailedException} means "the item definitely did not drop";
 * {@link DispenseUncertainException} means "the outcome cannot be determined".
 * Normal return means the drop sensor confirmed delivery.
 */
public interface Dispenser {
    void dispense(String slot) throws DispenseFailedException, DispenseUncertainException;

    /** The item definitely was not delivered (for example the motor reported a jam before the spiral turned). */
    final class DispenseFailedException extends Exception {
        public DispenseFailedException(String message) {
            super(message);
        }
    }

    /** The item may or may not have dropped (for example the sensor timed out after the motor ran). */
    final class DispenseUncertainException extends Exception {
        public DispenseUncertainException(String message) {
            super(message);
        }
    }
}
