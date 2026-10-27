package lld.m05.decoratorchainandpipelines;

import java.util.List;
import java.util.Objects;

/** Builds an immutable chain: links are not mutated after construction, so reordering means building a new chain. */
public final class Pipeline {
    private Pipeline() {
    }

    public static Handler build(List<Middleware> middlewares, Handler terminal) {
        Objects.requireNonNull(terminal, "terminal");
        List<Middleware> copy = List.copyOf(middlewares);
        Handler head = terminal;
        for (int i = copy.size() - 1; i >= 0; i--) {
            Middleware m = copy.get(i);
            Handler next = head;
            head = request -> m.handle(request, next);
        }
        return head;
    }
}
