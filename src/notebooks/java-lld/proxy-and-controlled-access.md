---
title: "Proxy and controlled access"
subtitle: "Put a stand-in with the same interface in front of a real object to create it late, refuse callers, cache answers or record calls, and know what the stand-in cannot hide."
description: "Build lazy, protection, caching and JDK dynamic proxies over one DocumentStore interface, trace a handler that leaks reflection wrappers, show a cache going stale when someone writes around it, and separate Proxy from Decorator, Adapter and Facade."
readingTime: "16 min"
---

A **Proxy** is an object that implements the same interface as another object, the **real subject**, and receives the calls instead of it. After doing its own work the proxy usually forwards the call, but it decides whether, when and how. Refactoring.Guru lists the common jobs: lazy creation of an expensive object (a *virtual proxy*), checking credentials (a *protection proxy*), talking to an object on another machine (a *remote proxy*), logging, and caching results.[^rg-proxy] The client cannot tell the stand-in from the real thing, which is the point and also the danger. Every property the real object has that is *not* in the interface, such as latency, failure modes, identity and freshness, can change behind the client's back. This lesson builds four proxies over one interface, runs each against its failure, and then says when a plain method call is the better design.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/proxy-and-controlled-access.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/proxy-and-controlled-access.svg" width="960" height="540" loading="lazy" alt="A client calls the DocumentStore interface. Three layers sit in front of the real store: an authorization check that can refuse a call, a bounded cache that can answer from memory, and a lazy holder that creates the real store on first use. A denied call stops at the first layer, a cache hit stops at the second, and only a cache miss reaches the real store. A second panel shows a direct write that bypasses the cache and leaves the cached value stale." /></a>
  <figcaption>Figure 1. Layers that implement one interface. Each layer may answer without forwarding, so the real store sees only the calls that survive every check. A write that goes around the cache is invisible to it.</figcaption>
</figure>

## The shared interface

All the proxies implement `DocumentStore`, the subject interface, and so does the real subject `InMemoryDocumentStore`:

```java
public interface DocumentStore {
    String read(String id) throws MissingDocumentException;

    void write(String id, String text);

    final class MissingDocumentException extends Exception {
        public MissingDocumentException(String id) {
            super("no document " + id);
        }
    }
}
```

Two details matter later. `read` declares a **checked** exception, so any proxy must either forward it or declare it. And the interface carries no caller identity, no timeout and no I/O exception, so it cannot express "this call may be slow, remote or forbidden". A proxy adds those behaviors without being able to add them to the signature. Refactoring.Guru also notes that if no service interface exists, you should extract one so proxy and service are interchangeable, and that extraction is not always possible when many clients already depend on the class.[^rg-proxy]

The real subject counts how many reads reached it (`reads()`), which is how the tests see through the proxies: a proxy that works leaves a *smaller* count than the number of client calls.

## Virtual proxy: create the real object late

`LazyDocumentStore` takes a `Supplier` and builds the real store only when a call arrives:

```java
private synchronized DocumentStore real() {
    if (real == null) {
        real = Objects.requireNonNull(factory.get(), "factory returned null");
    }
    return real;
}
```

Three behaviors are tested. `lazyProxyCreatesTheRealStoreOnceOnFirstUse` asserts zero creations after construction and one after a write and read. `lazyProxyCreatesOnceUnderConcurrentFirstUse` releases eight tasks together from a `CountDownLatch`, each writing a different id, and asserts exactly one creation. The method is `synchronized`, so under the JLS a thread must acquire the monitor of `this` before running the body, and the check and the assignment cannot interleave.[^jls-sync] Without that, two threads could both see `null` and both build a store, and one store would silently lose the other's writes.

The third test is the important edge case. `lazyProxyDoesNotCacheAFailedCreation` uses a supplier that throws `IllegalStateException("backend down")` on the first attempt only. The first write fails with that exception; the field was never assigned, so the second write retries and succeeds, and the attempt counter reads 2. A lazy proxy that stored the failure (or a half-built object) would turn one transient outage into a permanent one. The `requireNonNull` guard protects the opposite case: a supplier that returns `null` fails with a clear message instead of a `NullPointerException` on a later call.

Note the cost. The first caller pays the creation time inside an ordinary `read` or `write`, so latency that the interface never mentioned appears at an unpredictable moment, and the creation runs while holding the proxy's monitor, so concurrent first callers wait for it. If creation can take seconds, a startup warm-up is often the better design than a hidden lazy proxy.

## Protection proxy: refuse before touching the subject

`AuthorizedDocumentStore` implements the same interface and checks a role before forwarding:

```java
@Override
public String read(String id) throws MissingDocumentException {
    require("reader", "read " + id);
    return delegate.read(id);
}

private void require(String role, String action) {
    if (!roles.contains(role)) {
        throw new AccessDeniedException("role " + role + " required to " + action);
    }
}
```

Because the interface has no caller parameter, the proxy is built **per caller** with that caller's roles (copied with `Set.copyOf`, so the caller cannot add a role later by mutating its own set). `protectionProxyDeniesBeforeTouchingTheRealStore` builds a reader and a role-less caller over one real store. The reader reads, and its write throws `AccessDeniedException`; the role-less caller's read throws as well. Afterwards `real.reads()` is 1: only the permitted read ever arrived, and the two refusals never reached the subject. The trace is simply `client -> Authorized.require -> throw`, with the delegate line never executed.

The edge cases are about what the proxy does *not* protect. Anyone holding a direct reference to `InMemoryDocumentStore` bypasses every check, as the test itself does when it calls `real.read` at the end. A protection proxy is therefore only as strong as the discipline that hands out the proxy and never the subject, usually by constructing the subject inside a factory or module and exposing only the proxy. It also checks one thing at one moment: roles are fixed at construction, so a revoked role stays valid for that proxy instance. Where revocation matters, the proxy must consult a live authority on each call, which makes it a dependency with its own failure modes. The exception type is unchecked, which keeps `DocumentStore` unchanged but means callers do not see refusal in the signature.

## Caching proxy: faster reads, a new consistency question

`CachingDocumentStore` keeps recent reads in an access-ordered `LinkedHashMap` whose `removeEldestEntry` drops the least recently used entry once `size() > maxEntries`. `LinkedHashMap` documents the access-order constructor as well suited to LRU caches, and documents that in an access-ordered map even a plain `get` is a *structural modification*, so a map shared between threads must be synchronized externally.[^lhm] That is why both `read` and `write` are `synchronized` here: a read mutates the cache's order.

```java
public synchronized String read(String id) throws MissingDocumentException {
    String hit = cache.get(id);
    if (hit != null) {
        return hit;
    }
    String text = delegate.read(id);
    cache.put(id, text);
    return text;
}

public synchronized void write(String id, String text) {
    delegate.write(id, text);
    cache.remove(id);
}
```

Walk through three tests. In `cachingProxyServesRepeatReadsAndInvalidatesOnItsOwnWrites` the write goes through the proxy, two reads of `a` return `v1` while the real store counts one read, then a second write evicts the entry, so the next read returns `v2` and the real count becomes 2. In `cachingProxyIsBoundedAndDoesNotCacheMisses` the bound is 2 and ids `a`, `b`, `c` are read in order, so `a` is evicted; reading `a` again reaches the real store, and a missing id throws `MissingDocumentException` twice and reaches the store twice, because a failed lookup is never stored.

The failure is `cachingProxyIsStaleWhenSomeoneWritesAroundIt`. The test writes `v1` directly on the real store, reads it through the cache, writes `v2` directly, and the cache still answers `v1` while the real store answers `v2`. The class comment states the contract: it is correct only while every writer goes through this proxy. This is the same staleness window that the HLD lesson on [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/) treats at system scale; the in-process version has no network in it, but the rule is identical, so a second writer needs an invalidation channel, a time-to-live or no cache at all.

Other limits to know. The cache holds its monitor while calling the delegate on a miss, so a slow real read blocks every other call, hits included. The `hit != null` test treats `null` as a miss, so a subject that can return `null` would be re-read each time. The key is the id only, and the stored value is an immutable `String`; caching a mutable object would let one caller change what the next caller sees. For a fuller cache design see [case: an in-memory cache](/java-lld/case-in-memory-cache/).

## Dynamic proxy: one handler for every method

Writing a forwarding class per interface is repetitive when the added behavior is uniform, such as recording an audit line for each call. The JDK can generate the class. `Proxy.newProxyInstance` takes a class loader, an array of interfaces and an `InvocationHandler`, and returns an object whose class is created at runtime and implements exactly those interfaces. Every call through one of them is encoded and delivered to the handler's `invoke` with the proxy, a `Method` and an argument array.[^jdk-proxy] `AuditedProxy.wrap` uses it:

```java
InvocationHandler handler = (proxy, method, args) -> {
    if (method.getDeclaringClass() == Object.class) {
        return objectMethod(proxy, target, method, args);
    }
    try {
        Object result = invoke(target, method, args);
        log.record(method.getName() + " ok");
        return result;
    } catch (Throwable t) {
        log.record(method.getName() + " threw " + t.getClass().getSimpleName());
        throw t;
    }
};
```

Three Java rules shape the code. First, only **interfaces** can be proxied: the documentation requires interface `Class` objects, not classes, and `wrap` rejects a class up front with `IllegalArgumentException` (tested with `InMemoryDocumentStore.class`).[^jdk-proxy] Second, `hashCode`, `equals` and `toString` declared in `Object` are dispatched to the handler too, with `Object` as the declaring class, so the handler must define them; here `equals` is identity, `hashCode` is `System.identityHashCode` and `toString` prints `Audited[...]`, which `objectMethodsOnTheProxyHaveProxyIdentity` checks.[^jdk-proxy] Third, the rules about exceptions.

### Failure trace: the leaked wrappers

`Method.invoke` reports any exception thrown by the invoked method by wrapping it in `InvocationTargetException`, a *checked* exception.[^jdk-method] The handler's own `throws` rule says that a checked exception thrown from `invoke` which is not assignable to a type declared by the interface method is wrapped again, in the unchecked `UndeclaredThrowableException`.[^jdk-handler][^jdk-ute] The anti-example `NaiveHandlerProxy` forwards with `method.invoke(target, args)` and nothing else. Calling `read("zzz")` on it gives this chain:

1. The real store throws `MissingDocumentException`.
2. `Method.invoke` wraps it in `InvocationTargetException`.
3. The handler lets that propagate. It is checked and `read` declares only `MissingDocumentException`, so the proxy throws `UndeclaredThrowableException` with the `InvocationTargetException` as its cause, and the real exception sits one level deeper.

The test `naiveHandlerLeaksReflectionWrappers` asserts exactly this: the thrown type, then `getCause()` is the `InvocationTargetException`, then its cause is `MissingDocumentException`. Any client written as `catch (MissingDocumentException e)` would be bypassed, and retry logic keyed on that type would treat a normal "not found" as an unknown failure. `AuditedProxy` fixes it with a four-line helper that unwraps and rethrows the original:

```java
try {
    return method.invoke(target, args);
} catch (InvocationTargetException e) {
    throw e.getCause();
}
```

Now `auditedProxyRecordsOutcomesAndRethrowsTheOriginalExceptions` sees `MissingDocumentException` itself, and the log reads `write ok`, `read ok`, `read threw MissingDocumentException`. `auditedProxyPropagatesRuntimeExceptionsUnchanged` wraps a deny-all `AuthorizedDocumentStore` and sees `AccessDeniedException` and the single entry `write threw AccessDeniedException`. The audit proxy neither swallows nor translates failures; it records and rethrows. `AuditLog` is bounded (oldest entry dropped beyond its capacity, tested with capacity 2) and synchronized, because the handler may be called from many threads.

Costs of this approach: stack traces gain reflection frames, the call is dispatched dynamically, a `Method` that returns a primitive must not get a `null` back from the handler (the handler contract turns that into `NullPointerException`),[^jdk-handler] and a typo in a method-name string compiles. A hand-written proxy is checked by the compiler; a dynamic one is checked by tests. Use the dynamic form when one cross-cutting behavior must cover an interface that changes, and the explicit class when behavior differs per method, as authorization and caching do here.

## Composing proxies: order is part of the design

Proxies implement one interface, so they nest. `proxiesComposeAndOrderMatters` builds `Authorized(Caching(Lazy(real)))` with the `reader` role, reads `a` twice and asserts the real store was read once; the lazy layer built nothing until the first call, and the cache answered the second. In the second half, a role-less `Authorized` sits *outside* a cache that already holds `a`, and the read is refused although the value is cached. The refusal is decided before the cache is consulted.

Reversing that order is an analysis from the code rather than a test in this project: with the cache *outside* the guard, a hit would be answered from memory without the guard ever running, so a cached document could be served to a caller who lacks the role. Put **authorization outermost** and caching inside. Likewise a logging proxy placed outside the guard records refusals, and one placed inside records only permitted calls; the choice is a policy to write down. This is the same ordering concern as in [decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/), and the stack should be assembled in one place.

## Remote proxies and the limit of "same interface"

A remote proxy forwards calls over a network. This project does not implement one: `DocumentStore` has no timeout, no I/O exception and no idempotency marker, so a remote version would have to either invent unchecked exceptions for timeouts or change the interface. Refactoring.Guru points to a related cost: a proxy's response can be delayed.[^rg-proxy] If callers must reason about latency, partial failure or retries, that belongs in the interface (a checked exception, a deadline parameter, an asynchronous return type) and the "transparent" stand-in stops being transparent. See [timeouts and cancellation](/java-lld/interruption-cancellation-and-timeouts/) and [dependency inversion and seams](/java-lld/dependency-inversion-and-seams/).

## Proxy, decorator, adapter, facade

| Question | Proxy | Decorator | Adapter | Facade |
|---|---|---|---|---|
| Interface relative to the subject | Same | Same (the component's) | Different, converts one to another | New and simpler |
| Typical purpose | Control access: lazy, guard, cache, remote | Add behavior in layers | Make an incompatible class usable | Hide a subsystem behind a few calls |
| Who controls the subject's lifecycle | Often the proxy (as in `LazyDocumentStore`) | The client composes the stack | The adapter wraps what it is given | The facade owns or coordinates parts |
| May it refuse to forward | Yes, by design | No, must keep the contract | Not normally | Not normally |

Refactoring.Guru draws the same lines: an adapter changes the interface while a proxy keeps it, a decorator enhances the interface, and a proxy usually manages the life cycle of its service whereas decorators are composed by the client; it also notes that Decorator and Proxy have similar structures but very different intents.[^rg-proxy] In code the structures coincide. In `LazyDocumentStore` the reason to exist is *access control over creation*, so it is a proxy; `Discounted` in the other lesson exists to *change a result*, so it is a decorator. Compare [adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/).

Static factories are a separate matter. `AuditedProxy.wrap` is a **static factory method**, a named function that returns an object and hides its class. It is not the **Factory Method** pattern, which needs a creator class whose subclasses override the creation step. Refactoring.Guru's own implementation advice, to consider a creation method that decides whether a client gets a proxy or the real service, can be either a simple static method or a full factory method.[^rg-proxy] See [construction, factories and builders](/java-lld/construction-factories-and-builders/).

## Trade-offs

| Choice | Gain | Cost |
|---|---|---|
| Lazy proxy | No startup cost for an unused subject | First call pays an unexpected delay; failure handling must not cache errors |
| Protection proxy | Policy in one place; subject unchanged | Bypassed by any direct reference; decision made once per construction |
| Caching proxy | Fewer calls to a slow subject | Stale data when writers go around; one lock around misses; memory bound needed |
| Dynamic JDK proxy | One handler covers every method | Interface only; reflection wrappers to unwrap; weaker compile-time checking |
| Several proxies nested | Each concern isolated and testable | Order bugs; deeper stack traces; harder to see what the subject receives |

## When not to use a proxy

- **The behavior belongs in the subject.** If every caller must be authorized, a check inside the real class cannot be bypassed by a leaked reference.
- **One caller, one rule.** A guard clause at the single call site is clearer than a class hierarchy.
- **The stand-in would lie.** If latency or failure of the real operation matters to the caller, put that in the interface instead of hiding it.
- **A framework already generates the proxy.** Know what it does with exceptions, identity and class-based targets before relying on it.
- **Data must be fresh.** A cache with unknown writers is a hazard; use the database's own guarantees or invalidate explicitly.

## Exercise

Add a **rate-limiting proxy** and a **read-only proxy** to the project, and prove their ordering.

1. `ReadOnlyDocumentStore` forwards `read` and throws `AccessDeniedException` on `write` without calling the delegate. Test that the real store's content is unchanged.
2. `LimitedDocumentStore` allows at most N calls per instance and then throws `IllegalStateException`. Count with an `AtomicInteger` or a synchronized counter; do not use `Thread.sleep`.
3. Write one test where the limiter wraps the cache and another where the cache wraps the limiter, with a repeated read, and record how many calls each counts against the limit.
4. In a short note, say which outer layer you would ship and why, and name one way a direct reference could bypass your design.

**Acceptance criteria:** each proxy implements `DocumentStore` and does not change it; refused calls provably never reach the real store (assert via `reads()` or content); concurrent calls cannot exceed the limit (test with a latch and a bounded executor shut down in `finally`); and each test states the expected counts explicitly.

<details class="knowledge-check">
<summary>Why did the naive handler throw <code>UndeclaredThrowableException</code> for a missing document, and what should the order of an authorization layer and a cache be?</summary>

`Method.invoke` wraps whatever the real method throws in the checked `InvocationTargetException`. The naive handler let it escape, but the interface method `read` declares only `MissingDocumentException`, so the proxy mechanism wrapped the undeclared checked exception in an unchecked `UndeclaredThrowableException`. The real exception ends up two causes deep and `catch (MissingDocumentException)` never fires. The fix is to catch `InvocationTargetException` in the handler and rethrow `getCause()`, which `AuditedProxy` does.

Authorization should be the outermost layer. If a cache sat outside the guard, a hit would be answered without the guard running and could serve data to a caller without the role. With the guard outside, as in `proxiesComposeAndOrderMatters`, the role-less caller is refused even when the value is cached.

For the exercise, expect the limiter-outside-cache stack to count every client call against the limit, including cache hits, and the cache-outside-limiter stack to count only the calls that miss; which is right depends on whether the limit protects the client or the subject.

</details>

**Takeaway:** a proxy is a same-interface stand-in that decides whether and when to reach the real object; build each kind for one job, unwrap and rethrow the original exceptions, put authorization outermost, and remember that any property the interface does not state can change behind the client.

Evidence: [DocumentStore.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/DocumentStore.java), [LazyDocumentStore.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/LazyDocumentStore.java), [AuthorizedDocumentStore.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/AuthorizedDocumentStore.java), [CachingDocumentStore.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/CachingDocumentStore.java), [AuditedProxy.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/AuditedProxy.java), [NaiveHandlerProxy.java](/examples/java-lld/src/main/java/lld/m05/proxyandcontrolledaccess/demo/NaiveHandlerProxy.java), [ProxyTest.java](/examples/java-lld/src/test/java/lld/m05/proxyandcontrolledaccess/ProxyTest.java). Run `mvn -Dtest='lld.m05.proxyandcontrolledaccess.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 62 test executions, 0 failures; the concurrent first-use test runs 50 times. Related: previous lesson [composite and iterator contracts](/java-lld/composite-and-iterator-contracts/), next [abstract factory and prototype](/java-lld/abstract-factory-and-prototype/), [decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/), [synchronized monitors and visibility](/java-lld/synchronized-monitors-and-visibility/), [access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/).

## References

[^rg-proxy]: Refactoring.Guru, [Proxy](https://refactoring.guru/design-patterns/proxy): intent and structure; the applicability list (virtual, protection, remote, logging, caching, smart reference); the implementation steps (extract an interface, lifecycle ownership, a creation method); pros and cons including delayed responses; and the relations with Adapter, Decorator and Facade. Secondary source; read in full.
[^jdk-proxy]: Oracle, [java.lang.reflect.Proxy, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/Proxy.html): proxy classes and instances; dispatch to the invocation handler; `Object` methods `hashCode`, `equals` and `toString`; the `newProxyInstance` restrictions (interfaces only, `IllegalArgumentException`). Primary source; class description and `newProxyInstance` read.
[^jdk-handler]: Oracle, [java.lang.reflect.InvocationHandler, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/InvocationHandler.html): the `invoke` parameters, return-value rules (primitive return and `null`) and the checked-exception rule that produces `UndeclaredThrowableException`. Primary source; `invoke` read.
[^jdk-ute]: Oracle, [java.lang.reflect.UndeclaredThrowableException, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/UndeclaredThrowableException.html): an unchecked exception that wraps an undeclared checked exception thrown by a handler. Primary source; read in full.
[^jdk-method]: Oracle, [java.lang.reflect.Method, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/Method.html) `invoke`, and [InvocationTargetException](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/InvocationTargetException.html): the checked wrapper for an exception thrown by the invoked method, with `getCause`. Primary source; `invoke` and the exception class read.
[^jls-sync]: Oracle, [The Java Language Specification, Java SE 21, section 8.4.3.6, synchronized Methods](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): a synchronized instance method acquires the monitor of `this` before running. Primary source; section read.
[^lhm]: Oracle, [java.util.LinkedHashMap, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html): access-order mode, `removeEldestEntry`, and the statement that `get` on an access-ordered map is a structural modification requiring external synchronization. Primary source; class description read.
