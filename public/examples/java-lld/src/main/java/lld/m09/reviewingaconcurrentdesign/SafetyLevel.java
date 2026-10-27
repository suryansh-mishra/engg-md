package lld.m09.reviewingaconcurrentdesign;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Documents the thread-safety claim a class makes, so a reviewer can check the claim instead of
 * guessing it. The annotation proves nothing by itself; it makes the claim explicit and
 * test-checkable (see the reflection test in this package).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SafetyLevel {
    enum Level {
        /** State never changes after construction and no mutable state is shared. */
        IMMUTABLE,
        /** Callers need no external synchronization; the class guards its own invariants. */
        THREAD_SAFE,
        /** Safe only if callers follow a documented protocol (for example, lock while iterating). */
        CONDITIONALLY_THREAD_SAFE,
        /** Callers must synchronize externally or avoid sharing. */
        NOT_THREAD_SAFE,
        /** Confined to one thread by design; sharing it is a bug. */
        CONFINED
    }

    Level value();
}
