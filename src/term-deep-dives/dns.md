---
title: "DNS"
description: "How cached answers, two kinds of 'no', and cached failures decide what a client sees after a record changes."
readingTime: "9 min"
---

The definition says answers are cached and that a successful lookup is not proof of reachability. The more useful question is the reverse: after you change DNS, what will a client see, and for how long? The answer depends on four different kinds of result, each cached under its own rule.

## How it works: ask nearby, trust the clock on each entry

A lookup passes through several places before it reaches an authoritative server. The runtime or operating system may answer from a hosts file or its own cache, then a resolver answers from its cache, and only on a miss does a query go upstream. Which of these exist depends on the system, and the name-service switch decides which sources the C library consults and in what order, so some names are never sent to DNS at all.[^deep-dns-nss] What every caching layer has in common is the record's TTL. The owner sets it as the interval the record may be cached before the source should be consulted again.[^deep-dns-ttl] For normal reuse of a fresh entry it is the limit on *how stale a client may be*, not a schedule for refreshing. It is not an unconditional end-to-end bound, though. RFC 8767 lets a recursive resolver use an expired record as though it were unexpired when it cannot refresh it, and runtime caches or pooled connections that already exist can outlive a DNS TTL.[^deep-dns-stale] The model below follows only the ordinary rule.

Not every "no" is the same. If the name exists but has no record of the requested type, the response is a success (`NOERROR`) with no answers, called NODATA. If the name does not exist, the response code is `NXDOMAIN`. Resolvers may cache both, using a TTL taken from the zone's SOA record carried in the response, but the scope differs: NXDOMAIN applies to the name for every type, while NODATA applies only to that name and type.[^deep-dns-neg]

| Result | Response | What it means | Cached under | TTL comes from |
| --- | --- | --- | --- | --- |
| Answer | `NOERROR`, records | The name has this data | name + type | the record |
| NODATA | `NOERROR`, no answers | Name exists, no records of this type | name + type | SOA in the response |
| NXDOMAIN | `NXDOMAIN` | Name does not exist | name (all types) | SOA in the response |
| Failure | `SERVFAIL` or no usable answer | Resolution did not work | per implementation | resolver policy, 1 s to 5 min |

<figure class="lesson-figure">
  <a href="/images/terms/dns.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/dns.svg" width="960" height="440" loading="lazy" alt="A lookup flows from the application through local sources and the resolver cache to the upstream authoritative server, which is asked only on a miss. The upstream result is one of four kinds: an answer cached by name and type for the record TTL, NODATA cached by name and type with an SOA-derived TTL, NXDOMAIN cached by name for all types with an SOA-derived TTL, and a failure cached for at least 1 second and at most 5 minutes with backoff." /></a>
  <figcaption>Each kind of result is stored under a different key and for a different time. A fresh entry in any layer answers before the authority is asked.</figcaption>
</figure>

Failures were an optional cache in the older specification. RFC 9520 now requires resolvers to cache resolution failures for at least one second and no more than five minutes, to back off on persistent failures, and to let operators configure the minimum.[^deep-dns-fail] The purpose is to stop a broken name from turning every client retry into more upstream load.

## Read the code: a model on real wire format

[dns.py](/examples/terms/dns.py) is a model, not a measurement of any real resolver. A fake in-process authority builds genuine DNS response messages as bytes, a small resolver parses them, and time is a fake clock, so nothing sleeps and no network is used. The resolver's cache logic includes this failure path. Its policy of a one-second start and doubling is the program's own choice within the RFC's bounds:

```python
failed = self.failures.get((name, qtype))
if failed and failed[0] > self.now:
    return "SERVFAIL", "failure-cache"
rcode, answers, soa_ttl = parse(self.authority.query(name, qtype))
if rcode == SERVFAIL:
    duration = failed[1] if failed else MIN_FAIL_TTL
    self.failures[(name, qtype)] = (self.now + duration, min(duration * 2, MAX_FAIL_TTL))
    return "SERVFAIL", "upstream"
```

Run `python3 dns.py` (Python 3, standard library only, no network). It printed the following on macOS (Darwin arm64, Python 3.14.5) and exited 0:

```text
1. TTL cache survives a change at the authority
  t=     0  A www                  -> 192.0.2.10   (upstream)
  t=    20  A www (data changed)   -> 192.0.2.10   (cache)
  t=    61  A www (TTL passed)     -> 192.0.2.99   (upstream)
2. NODATA and NXDOMAIN are different answers with different cache scope
  wire: AAAA www.example.test -> rcode=0 answers=0 SOA ttl=30
  wire: AAAA nope.example.test -> rcode=3 answers=0 SOA ttl=30
  t=    61  AAAA www               -> NODATA       (upstream)
  t=    61  AAAA nope              -> NXDOMAIN     (upstream)
  t=    61  A nope                 -> NXDOMAIN     (cache)
  t=    61  MX www                 -> NODATA       (upstream)
3. A failure is cached briefly, then retried with backoff; recovery is not instant
  t= 100.0  A api                  -> SERVFAIL     (upstream)
  t= 100.5  A api                  -> SERVFAIL     (failure-cache)
  t= 101.0  A api (1 s later)      -> SERVFAIL     (upstream)
  t= 102.0  A api (fixed)          -> SERVFAIL     (failure-cache)
  t= 103.0  A api (cache over)     -> 192.0.2.20   (upstream)
OK
```

In part 1 the authority's data changed at t=20, and the resolver still returned the old address from cache. After the 60-second TTL it fetched the new one. In part 2 the two "no" answers differ in the response code, `0` against `3`, though both have no answers. The second query shows the scope: once `nope` is known missing, a query for another type is answered from the cache, whereas a query for a different type of an existing name (`MX www`) goes upstream because the NODATA entry was for `AAAA`. Part 3 is the operational surprise. The failure was fixed at t=102, but the lookup at t=102 still reported failure, and success came only at 103 when the entry expired. Of five lookups, three reached the authority.

## Failure case: "I fixed the record, so why does it still fail?"

Three delays stack. A client normally holds a positive answer until its TTL ends, or longer if a resolver is serving stale data or an existing connection simply stays open. A client that asked before you created the name may hold NXDOMAIN until the SOA-derived time ends. And a failing resolution can be remembered for up to five minutes. The first and third are ordinary cache behaviour, so the repair is to wait, lower TTLs *before* a planned change, and pick a sensible SOA negative TTL, not to flush every cache in the path.

Two related mistakes show up in code. Treating NXDOMAIN and NODATA as one error makes a client conclude that a host does not exist when it merely lacks an AAAA record. And treating a successful answer as readiness fails in the opposite direction: the address may be stale or the server may not be listening, which only the connection attempt reveals (see [TCP](/notebook/tcp/)). The model also omits many real details. Resolvers differ on how they key failures, runtimes and sidecars may cache separately from the OS, and some libraries have their own timeouts. Check what your stack does before relying on a number.

## Related mechanisms

[DNS resolution, caching and failures](/networking/dns-resolution-caching-and-failures/) walks the full resolution path including recursion and delegation, and [dns_cache_demo.py](/examples/networking/dns_cache_demo.py) is a further experiment on caching. Retried lookups multiply load, which is the subject of [timeouts, deadlines and retry amplification](/networking/timeouts-deadlines-and-retry-amplification/). The stale-copy problem is the same one described in [freshness and invalidation](/system/learn/freshness-and-invalidation/).

<details class="knowledge-check">
<summary>You create <code>reports.example.test</code> at 10:00. A client looked it up at 09:59 and got NXDOMAIN, with an SOA-derived negative TTL of 5 minutes. When may that client see the new record, and does a lookup for a different type change the answer?</summary>

It may keep seeing NXDOMAIN until about 10:04, when the cached entry's negative TTL would run out. That is a maximum for ordinary caching, not a guaranteed minimum: a resolver may evict or refresh the entry earlier, so the client might see the new record sooner. Another type's lookup is also answered "does not exist" while that entry is still held, because NXDOMAIN is cached for the name across all types. NODATA would have affected only the one type.

</details>

## Takeaway

DNS has four cached outcomes with four scopes, and each has a clock. With ordinary TTL-respecting caches, a change at the authority is typically visible once the cached entries on the path have expired or been evicted, including remembered misses and failures; serve-stale, runtime caches and long-lived connections can extend that. Distinguish NXDOMAIN from NODATA, lower TTLs ahead of changes, and treat a resolved address as a starting point for the connection, not proof that it will work.

## References

[^deep-dns-nss]: Linux man-pages, [nsswitch.conf(5)](https://man7.org/linux/man-pages/man5/nsswitch.conf.5.html), as retrieved: the `hosts` database is consulted through configured sources in order, one of which is `/etc/hosts`. That runtimes and operating systems may also cache is a general property this note does not tie to a single document; the program models only a resolver cache.
[^deep-dns-ttl]: IETF, [RFC 1035](https://www.rfc-editor.org/rfc/rfc1035#section-3.2.1), §3.2.1 "RR definitions: Format": TTL is a signed 32-bit interval that the record may be cached before the source should again be consulted; zero means do not cache.
[^deep-dns-stale]: IETF, [RFC 8767](https://www.rfc-editor.org/rfc/rfc8767#section-4), §4 "Standards Action": the TTL is the duration a record MAY be cached before the source MUST again be consulted, and "if the data is unable to be authoritatively refreshed when the TTL expires, the record MAY be used as though it is unexpired"; a resolver returning stale records MUST set their TTL above 0 (30 seconds recommended). Runtime caches and existing connections outliving a DNS TTL are general behaviours not tied to one document here.
[^deep-dns-neg]: IETF, [RFC 2308](https://www.rfc-editor.org/rfc/rfc2308), §2.1 "Name Error" and §2.2 "No Data," and §5 "Caching Negative Answers": the negative TTL is carried by the SOA in the authority section (the minimum of SOA TTL and MINIMUM); NXDOMAIN is cached by name and class, and NODATA by name, type and class.
[^deep-dns-fail]: IETF, [RFC 9520](https://www.rfc-editor.org/rfc/rfc9520#section-3.2), §3.2 "Caching": resolvers MUST cache resolution failures for at least 1 second, MUST NOT cache them longer than 5 minutes, SHOULD back off for persistent failures, and the minimum duration SHOULD be operator-configurable; RFC 9520 updates RFC 2308, where negative caching of failures was optional. The one-second start and doubling in the program are its own policy.
