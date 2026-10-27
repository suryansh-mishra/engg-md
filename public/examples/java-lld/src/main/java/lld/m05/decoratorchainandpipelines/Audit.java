package lld.m05.decoratorchainandpipelines;

import java.util.List;
import java.util.Objects;

/** Wraps the rest of the chain: logs the outcome whichever way it ends, and rethrows failures. */
public final class Audit implements Middleware {
    private final List<String> sink;

    public Audit(List<String> sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    @Override
    public Response handle(Request request, Handler next) {
        try {
            Response response = next.handle(request);
            sink.add(request.user() + " -> " + response.status());
            return response;
        } catch (RuntimeException e) {
            sink.add(request.user() + " -> error " + e.getClass().getSimpleName());
            throw e;
        }
    }
}
