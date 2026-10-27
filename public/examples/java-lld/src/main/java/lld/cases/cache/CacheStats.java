package lld.cases.cache;

/** Point-in-time counters. {@code loads} counts loader invocations that returned a value. */
public record CacheStats(long hits, long misses, long loads, long loadFailures, long capacityEvictions,
                         long expirations, long invalidations) {
}
