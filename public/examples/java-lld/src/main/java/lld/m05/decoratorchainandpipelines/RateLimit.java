package lld.m05.decoratorchainandpipelines;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Fixed-window limiter per user. A request consumes a slot before the rest of the chain runs, so everything placed
 * after it, including a rejection, has already been counted. Tracked users are capped, so memory is bounded.
 */
public final class RateLimit implements Middleware {
    private final Clock clock;
    private final Duration window;
    private final int maxPerWindow;
    private final int maxTrackedUsers;
    private final Map<String, Window> windows = new HashMap<>();

    public RateLimit(Clock clock, Duration window, int maxPerWindow, int maxTrackedUsers) {
        if (maxPerWindow < 1 || maxTrackedUsers < 1 || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("limits must be positive");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
        this.window = window;
        this.maxPerWindow = maxPerWindow;
        this.maxTrackedUsers = maxTrackedUsers;
    }

    @Override
    public Response handle(Request request, Handler next) {
        Instant now = clock.instant();
        synchronized (this) {
            Window w = windows.get(request.user());
            if (w == null || !now.isBefore(w.start.plus(window))) {
                if (w == null && windows.size() >= maxTrackedUsers) {
                    windows.values().removeIf(x -> !now.isBefore(x.start.plus(window)));
                    if (windows.size() >= maxTrackedUsers) {
                        return Response.rejected(503, "limiter full");
                    }
                }
                w = new Window(now);
                windows.put(request.user(), w);
            }
            if (w.count >= maxPerWindow) {
                return Response.rejected(429, "rate limit exceeded for " + request.user());
            }
            w.count++;
        }
        return next.handle(request);
    }

    synchronized int trackedUsers() {
        return windows.size();
    }

    private static final class Window {
        private final Instant start;
        private int count;

        private Window(Instant start) {
            this.start = start;
        }
    }
}
