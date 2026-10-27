package lld.m05.decoratorchainandpipelines;

/**
 * One link. It may answer the request itself (short-circuit) or call {@code next}. A link that does neither
 * silently drops the request; the pipeline cannot detect that, so tests must.
 */
@FunctionalInterface
public interface Middleware {
    Response handle(Request request, Handler next);
}
