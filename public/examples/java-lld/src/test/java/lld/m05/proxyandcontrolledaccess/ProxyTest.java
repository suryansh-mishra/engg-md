package lld.m05.proxyandcontrolledaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m05.proxyandcontrolledaccess.DocumentStore.MissingDocumentException;
import lld.m05.proxyandcontrolledaccess.demo.NaiveHandlerProxy;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class ProxyTest {
    @Test
    void lazyProxyCreatesTheRealStoreOnceOnFirstUse() throws Exception {
        AtomicInteger created = new AtomicInteger();
        LazyDocumentStore lazy = new LazyDocumentStore(() -> {
            created.incrementAndGet();
            return new InMemoryDocumentStore();
        });
        assertEquals(0, created.get());
        lazy.write("a", "x");
        assertEquals("x", lazy.read("a"));
        assertEquals(1, created.get());
    }

    @Test
    void lazyProxyDoesNotCacheAFailedCreation() {
        AtomicInteger attempts = new AtomicInteger();
        LazyDocumentStore lazy = new LazyDocumentStore(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("backend down");
            }
            return new InMemoryDocumentStore();
        });
        assertThrows(IllegalStateException.class, () -> lazy.write("a", "x"));
        lazy.write("a", "x");
        assertEquals(2, attempts.get());
    }

    @RepeatedTest(50)
    void lazyProxyCreatesOnceUnderConcurrentFirstUse() throws Exception {
        AtomicInteger created = new AtomicInteger();
        LazyDocumentStore lazy = new LazyDocumentStore(() -> {
            created.incrementAndGet();
            return new InMemoryDocumentStore();
        });
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String id = "d" + i;
                done.add(pool.submit(() -> {
                    go.await();
                    lazy.write(id, "v");
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : done) {
                f.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, created.get());
    }

    @Test
    void protectionProxyDeniesBeforeTouchingTheRealStore() throws Exception {
        InMemoryDocumentStore real = new InMemoryDocumentStore();
        real.write("a", "x");
        DocumentStore reader = new AuthorizedDocumentStore(real, Set.of("reader"));
        assertEquals("x", reader.read("a"));
        assertThrows(AccessDeniedException.class, () -> reader.write("a", "y"));
        DocumentStore nobody = new AuthorizedDocumentStore(real, Set.of());
        assertThrows(AccessDeniedException.class, () -> nobody.read("a"));
        assertEquals(1, real.reads());
        assertEquals("x", real.read("a"));
    }

    @Test
    void cachingProxyServesRepeatReadsAndInvalidatesOnItsOwnWrites() throws Exception {
        InMemoryDocumentStore real = new InMemoryDocumentStore();
        CachingDocumentStore cached = new CachingDocumentStore(real, 10);
        cached.write("a", "v1");
        assertEquals("v1", cached.read("a"));
        assertEquals("v1", cached.read("a"));
        assertEquals(1, real.reads());
        cached.write("a", "v2");
        assertEquals("v2", cached.read("a"));
        assertEquals(2, real.reads());
    }

    @Test
    void cachingProxyIsStaleWhenSomeoneWritesAroundIt() throws Exception {
        InMemoryDocumentStore real = new InMemoryDocumentStore();
        CachingDocumentStore cached = new CachingDocumentStore(real, 10);
        real.write("a", "v1");
        assertEquals("v1", cached.read("a"));
        real.write("a", "v2");
        assertEquals("v1", cached.read("a"));
        assertEquals("v2", real.read("a"));
    }

    @Test
    void cachingProxyIsBoundedAndDoesNotCacheMisses() throws Exception {
        InMemoryDocumentStore real = new InMemoryDocumentStore();
        CachingDocumentStore cached = new CachingDocumentStore(real, 2);
        for (String id : List.of("a", "b", "c")) {
            real.write(id, id);
            cached.read(id);
        }
        int before = real.reads();
        cached.read("a");
        assertEquals(before + 1, real.reads());
        assertThrows(MissingDocumentException.class, () -> cached.read("zzz"));
        assertThrows(MissingDocumentException.class, () -> cached.read("zzz"));
        assertEquals(before + 3, real.reads());
        assertThrows(IllegalArgumentException.class, () -> new CachingDocumentStore(real, 0));
    }

    @Test
    void auditedProxyRecordsOutcomesAndRethrowsTheOriginalExceptions() throws Exception {
        AuditLog log = new AuditLog(10);
        DocumentStore audited = AuditedProxy.wrap(DocumentStore.class, new InMemoryDocumentStore(), log);
        audited.write("a", "x");
        assertEquals("x", audited.read("a"));
        assertThrows(MissingDocumentException.class, () -> audited.read("zzz"));
        assertEquals(List.of("write ok", "read ok", "read threw MissingDocumentException"), log.entries());
    }

    @Test
    void auditedProxyPropagatesRuntimeExceptionsUnchanged() {
        AuditLog log = new AuditLog(10);
        DocumentStore denyAll = new AuthorizedDocumentStore(new InMemoryDocumentStore(), Set.of());
        DocumentStore audited = AuditedProxy.wrap(DocumentStore.class, denyAll, log);
        assertThrows(AccessDeniedException.class, () -> audited.write("a", "x"));
        assertEquals(List.of("write threw AccessDeniedException"), log.entries());
    }

    @Test
    void naiveHandlerLeaksReflectionWrappers() {
        DocumentStore naive = NaiveHandlerProxy.wrap(DocumentStore.class, new InMemoryDocumentStore());
        UndeclaredThrowableException e = assertThrows(UndeclaredThrowableException.class, () -> naive.read("zzz"));
        assertTrue(e.getCause() instanceof java.lang.reflect.InvocationTargetException);
        assertTrue(e.getCause().getCause() instanceof MissingDocumentException);
    }

    @Test
    void objectMethodsOnTheProxyHaveProxyIdentity() {
        DocumentStore a = AuditedProxy.wrap(DocumentStore.class, new InMemoryDocumentStore(), new AuditLog(2));
        DocumentStore b = AuditedProxy.wrap(DocumentStore.class, new InMemoryDocumentStore(), new AuditLog(2));
        assertEquals(a, a);
        assertNotEquals(a, b);
        assertEquals(a.hashCode(), a.hashCode());
        assertTrue(a.toString().startsWith("Audited["));
    }

    @Test
    void auditedProxyRejectsClassesAndLogIsBounded() {
        assertThrows(IllegalArgumentException.class,
                () -> AuditedProxy.wrap(InMemoryDocumentStore.class, new InMemoryDocumentStore(), new AuditLog(1)));
        AuditLog log = new AuditLog(2);
        log.record("1");
        log.record("2");
        log.record("3");
        assertEquals(List.of("2", "3"), log.entries());
        assertThrows(IllegalArgumentException.class, () -> new AuditLog(0));
    }

    @Test
    void proxiesComposeAndOrderMatters() throws Exception {
        InMemoryDocumentStore real = new InMemoryDocumentStore();
        real.write("a", "x");
        DocumentStore guardedOutside = new AuthorizedDocumentStore(
                new CachingDocumentStore(new LazyDocumentStore(() -> real), 4), Set.of("reader"));
        assertEquals("x", guardedOutside.read("a"));
        assertEquals("x", guardedOutside.read("a"));
        assertEquals(1, real.reads());

        CachingDocumentStore cache = new CachingDocumentStore(real, 4);
        cache.read("a");
        DocumentStore guardedInside = new AuthorizedDocumentStore(cache, Set.of());
        assertThrows(AccessDeniedException.class, () -> guardedInside.read("a"));
        assertEquals(2, real.reads());
    }
}
