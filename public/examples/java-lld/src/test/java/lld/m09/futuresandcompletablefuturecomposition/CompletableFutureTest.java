package lld.m09.futuresandcompletablefuturecomposition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lld.m09.futuresandcompletablefuturecomposition.OrderPipeline.Order;
import lld.m09.futuresandcompletablefuturecomposition.OrderPipeline.OutOfStockException;
import lld.m09.futuresandcompletablefuturecomposition.OrderPipeline.Receipt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class CompletableFutureTest {
    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        AtomicInteger n = new AtomicInteger(1);
        ThreadFactory named = r -> {
            Thread t = new Thread(r, "orders-" + n.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        pool = Executors.newFixedThreadPool(4, named);
    }

    @AfterEach
    void stopPool() throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    @Timeout(20)
    void concurrentCompositionEqualsTheBlockingVersionForEachInput() throws Exception {
        OrderPipeline pipeline = new OrderPipeline(pool, id -> 250, (id, q) -> q <= 5);
        for (int quantity = 1; quantity <= 4; quantity++) {
            Order order = new Order("o" + quantity, quantity);
            Receipt async = pipeline.place(order).get(5, TimeUnit.SECONDS);
            assertEquals(pipeline.placeBlocking(order), async);
            assertEquals(250L * quantity, async.totalMinorUnits());
        }
    }

    @Test
    @Timeout(20)
    void stagesRunOnTheNamedExecutorNotTheCommonPool() throws Exception {
        AtomicReference<String> pricingThread = new AtomicReference<>();
        OrderPipeline pipeline = new OrderPipeline(pool, id -> {
            pricingThread.set(Thread.currentThread().getName());
            return 1;
        }, (id, q) -> true);
        pipeline.place(new Order("o", 1)).get(5, TimeUnit.SECONDS);
        assertTrue(pricingThread.get().startsWith("orders-"));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void combinedResultWaitsForTheSlowerLeg() throws Exception {
        CountDownLatch priceDone = new CountDownLatch(1);
        CountDownLatch releaseStock = new CountDownLatch(1);
        OrderPipeline pipeline = new OrderPipeline(pool, id -> {
            priceDone.countDown();
            return 10;
        }, (id, q) -> {
            await(releaseStock);
            return true;
        });
        CompletableFuture<Receipt> result = pipeline.place(new Order("o", 2));
        await(priceDone);
        assertFalse(result.isDone());
        releaseStock.countDown();
        assertEquals(20, result.get(5, TimeUnit.SECONDS).totalMinorUnits());
    }

    @Test
    @Timeout(20)
    void failuresAreWrappedDifferentlyByGetAndJoinAndUnwrapFindsTheCause() {
        OrderPipeline pipeline = new OrderPipeline(pool, id -> 1, (id, q) -> false);
        CompletableFuture<Receipt> failed = pipeline.place(new Order("o", 1));
        ExecutionException viaGet = assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
        CompletionException viaJoin = assertThrows(CompletionException.class, failed::join);
        assertInstanceOf(OutOfStockException.class, OrderPipeline.unwrap(viaGet));
        assertInstanceOf(OutOfStockException.class, OrderPipeline.unwrap(viaJoin));
    }

    @Test
    @Timeout(20)
    void placeOrRejectTurnsLegFailuresIntoARejectedReceipt() throws Exception {
        OrderPipeline stockOut = new OrderPipeline(pool, id -> 1, (id, q) -> false);
        Receipt a = stockOut.placeOrReject(new Order("a", 1)).get(5, TimeUnit.SECONDS);
        assertEquals("REJECTED: out of stock: a", a.status());
        OrderPipeline pricingFails = new OrderPipeline(pool, id -> {
            throw new IllegalStateException("price service down");
        }, (id, q) -> true);
        Receipt b = pricingFails.placeOrReject(new Order("b", 1)).get(5, TimeUnit.SECONDS);
        assertEquals("REJECTED: price service down", b.status());
        assertEquals(0, b.totalMinorUnits());
    }

    @Test
    @Timeout(20)
    void orTimeoutFailsTheFutureButLeavesTheWorkRunning() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        OrderPipeline pipeline = new OrderPipeline(pool, id -> 1, (id, q) -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.set(true);
            } finally {
                ended.countDown();
            }
            return true;
        });
        CompletableFuture<Receipt> result = pipeline.placeWithDeadline(new Order("o", 1), 20, TimeUnit.MILLISECONDS);
        await(started);
        ExecutionException e = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        assertInstanceOf(TimeoutException.class, e.getCause());
        assertEquals(1, ended.getCount(), "the stock call is still running after the timeout");
        release.countDown();
        await(ended);
        assertFalse(interrupted.get());
    }

    @Test
    @Timeout(20)
    void cancelCompletesTheFutureWithCancellationButNeverInterruptsTheComputation() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        CompletableFuture<Integer> future = CompletableFuture.supplyAsync(() -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.set(true);
            } finally {
                ended.countDown();
            }
            return 1;
        }, pool);
        await(started);
        assertTrue(future.cancel(true));
        assertThrows(CancellationException.class, () -> future.get(5, TimeUnit.SECONDS));
        release.countDown();
        await(ended);
        assertFalse(interrupted.get(), "mayInterruptIfRunning has no effect on CompletableFuture");
    }
}
