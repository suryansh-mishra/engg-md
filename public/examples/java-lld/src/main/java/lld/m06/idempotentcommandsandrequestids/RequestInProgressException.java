package lld.m06.idempotentcommandsandrequestids;

/** The first attempt with this key has not finished. Retrying later is safe; it is not saved as a result. */
public final class RequestInProgressException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RequestInProgressException(String key) {
        super("request still in progress: " + key);
    }
}
