package lld.m09.futuresandcompletablefuturecomposition;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Places an order by running price lookup and stock reservation concurrently on an explicit
 * executor and combining the two results.
 *
 * <p>Design rules shown here: (1) every {@code *Async} stage names its executor instead of
 * falling back to {@code ForkJoinPool.commonPool()}; (2) stage functions are short and do not
 * block on other futures, so a bounded pool cannot starve itself; (3) failures are translated
 * once, at the edge, by unwrapping {@link CompletionException}; (4) a timeout is attached with
 * {@code orTimeout}, which completes the <em>future</em> exceptionally but does not stop the
 * underlying work.
 *
 * <p>Thread safety: stateless; the injected services must themselves be thread-safe.
 */
public final class OrderPipeline {
    public record Order(String id, int quantity) {}

    public record Receipt(String orderId, long totalMinorUnits, String status) {}

    public interface Pricing {
        long unitPriceMinor(String orderId);
    }

    public interface Stock {
        boolean reserve(String orderId, int quantity);
    }

    public static final class OutOfStockException extends RuntimeException {
        public OutOfStockException(String orderId) {
            super("out of stock: " + orderId);
        }
    }

    private final Executor executor;
    private final Pricing pricing;
    private final Stock stock;

    public OrderPipeline(Executor executor, Pricing pricing, Stock stock) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.pricing = Objects.requireNonNull(pricing, "pricing");
        this.stock = Objects.requireNonNull(stock, "stock");
    }

    /** Concurrent composition; completes exceptionally with the stage failure if either leg fails. */
    public CompletableFuture<Receipt> place(Order order) {
        CompletableFuture<Long> price = CompletableFuture.supplyAsync(() -> pricing.unitPriceMinor(order.id()), executor);
        CompletableFuture<Boolean> reserved =
                CompletableFuture.supplyAsync(() -> stock.reserve(order.id(), order.quantity()), executor);
        return price.thenCombine(reserved, (unit, ok) -> {
            if (!ok) {
                throw new OutOfStockException(order.id());
            }
            return new Receipt(order.id(), unit * order.quantity(), "PLACED");
        });
    }

    /** Never completes exceptionally: turns every failure into a REJECTED receipt. */
    public CompletableFuture<Receipt> placeOrReject(Order order) {
        return place(order).handle((receipt, failure) -> {
            if (failure == null) {
                return receipt;
            }
            return new Receipt(order.id(), 0, "REJECTED: " + unwrap(failure).getMessage());
        });
    }

    public CompletableFuture<Receipt> placeWithDeadline(Order order, long timeout, TimeUnit unit) {
        return place(order).orTimeout(timeout, unit);
    }

    /** The same business result computed on the calling thread, one step at a time. */
    public Receipt placeBlocking(Order order) {
        long unit = pricing.unitPriceMinor(order.id());
        if (!stock.reserve(order.id(), order.quantity())) {
            throw new OutOfStockException(order.id());
        }
        return new Receipt(order.id(), unit * order.quantity(), "PLACED");
    }

    /** Strips the wrapper exceptions that CompletableFuture adds around the real cause. */
    public static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
