package lld.m05.decoratorchainandpipelines;

/** Short-circuits with 400 when the request is malformed. */
public final class Validate implements Middleware {
    public static final int MAX_PAYLOAD = 100;

    @Override
    public Response handle(Request request, Handler next) {
        if (request.user().isBlank()) {
            return Response.rejected(400, "user must not be blank");
        }
        if (request.payload().length() > MAX_PAYLOAD) {
            return Response.rejected(400, "payload longer than " + MAX_PAYLOAD);
        }
        return next.handle(request);
    }
}
