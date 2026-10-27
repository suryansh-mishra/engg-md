package lld.m05.adapterandfacadeatboundaries;

/**
 * Stands in for a third-party client we cannot change. Amounts are whole cents, order references are
 * at most twelve upper-case characters, and the result is a coded string such as "00:AUTH42".
 */
public interface LegacyGateway {
    String submit(String orderRef, long cents) throws LegacyTimeoutException;

    class LegacyTimeoutException extends Exception {
        public LegacyTimeoutException(String message) {
            super(message);
        }
    }
}
