---
title: "DNS resolution, caching, and failures"
subtitle: "A name lookup is a cached, replicated, time-limited answer, not a live read of the truth."
description: "Follow a DNS lookup through the stub, recursive resolver and authoritative servers; see why positive and negative caches keep answers past a change, and how UDP, TCP and DNS over HTTPS fit."
readingTime: "10 min"
---

Before any connection starts, the application usually needs an address, and **DNS** supplies it. Treating the answer as "what the name means now" is the root of many outages. It is what some resolver was willing to say a while ago, and others may say something different.[^note-dns]

## Who answers

A client program normally asks a **local recursive resolver** that was configured on the host. The resolver walks the hierarchy for you: it queries a root server, follows the referral to a top-level-domain server, follows another referral to the zone's **authoritative** server, and returns the final record. It keeps what it learned, and answers later queries from that cache.[^book-resolution] Each cached record carries a **TTL**, the number of seconds it may be reused.[^rfc1035-ttl] The book's `dig` example also shows a CNAME chain: a name can point at another name, and each record in the chain has its own TTL.[^book-dig]

Between the application and the resolver there may be more cache layers: a system resolver service, the language runtime or a browser. A bare libc stub does not always cache, so do not assume either way. Each layer applies its own rules, so a zone TTL of 30 is a limit on how long a well-behaved cache may reuse the answer, not a promise that everyone will notice a change within 30 seconds.

## Negative answers are cached too

A lookup can fail in two different ways. A **negative answer**, such as NXDOMAIN (the name does not exist) or NODATA (the name exists but has no record of this type), is a valid result, and RFC 2308 lets resolvers cache it. The authoritative server supplies the lifetime in the SOA record: its TTL is the smaller of the SOA's own TTL and its MINIMUM field.[^rfc2308-ttl] A **resolution failure** (SERVFAIL, a timeout, or a DNSSEC validation failure) is different: it says nothing about whether the name exists. RFC 2308 made caching of these optional, but that is the historical rule.[^rfc2308-other] RFC 9520 (December 2023) updates RFC 2308 and now requires resolvers to keep a cache of resolution failures, including DNSSEC validation failures. Each entry must live at least 1 second and no longer than 5 minutes; while an entry is live, the resolver must not send the corresponding upstream queries again. A resolver may retry a given query to one server address over one transport at most twice (three queries in all) before treating that address as unresponsive for that query.[^rfc9520] So a failure is cached too, but briefly and for a different reason than NXDOMAIN: it protects upstream servers from repeated queries, and it can outlast the outage for up to its cache time.

The consequence is a classic deploy bug. If a client looks up `new-service.example` a moment before the record exists, the resolver may remember "no such name" for the negative TTL, and keep answering that after you create the record.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline showing positive and negative DNS cache lifetimes">
  <a href="/images/notebooks/networking/dns-cache-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the DNS cache timeline at full size">
    <img src="/images/notebooks/networking/dns-cache-timeline.svg" width="900" height="440" loading="lazy" alt="Application, recursive resolver and authoritative server at the top. Below, a 0 to 80 second timeline shows a positive answer cached for 30 seconds and still served after the server data changes at 10 seconds, and a negative answer cached for 60 seconds and still served after the name is created at 20 seconds." />
  </a>
  <figcaption>Figure 1. The resolver keeps serving what it has until each TTL ends, even after the data changed.</figcaption>
</figure>

A TTL is therefore a *permission to reuse*, never a switch. Lowering a TTL before a planned change only helps if you lower it at least as long ahead as the old TTL, so caches already holding the old value have expired. Failover through DNS is slow and uneven for the same reason; clients that keep long-lived connections do not re-resolve at all. Some resolvers also deliberately answer from expired data when the authoritative servers are unreachable (serve-stale), so a TTL is not a universal cutover bound.[^rfc8767]

## Which transport carries it

DNS is not "just UDP". Queries and answers classically go in a UDP datagram, limited to 512 octets when no extension is used, and a response that does not fit is truncated with the TC bit so that the client retries over TCP.[^rfc1035-udp] With EDNS(0), a requestor can advertise a larger UDP payload size, so 512 is not the threshold for all modern DNS traffic; the demo below does not use EDNS.[^rfc6891] RFC 7766 states that resolvers and servers must support both UDP and TCP, and that TCP is not an optional extra.[^rfc7766] **DNS over HTTPS** (RFC 8484) carries the same wire-format messages inside HTTP requests with media type `application/dns-message`, so they travel over a TLS-protected HTTP connection. HTTP caching then also applies: DoH servers should assign an explicit freshness lifetime, and any lifetime they assign must be no greater than the smallest TTL in the answer.[^rfc8484] Which of these your host uses is a configuration choice; the cache semantics above hold for all of them.

## Companion demo

`dns_cache_demo.py` is a toy responder and resolver on `127.0.0.1` with real UDP and TCP sockets and a fake clock. It builds and parses real DNS wire messages, but it is not a conforming server. It served 5 UDP queries and 1 TCP query on this Mac (Python 3.14, run 2026-10-23):

```text
t=0   app.test        192.0.2.10 (server via udp, ttl 30)
t=10  app.test        192.0.2.10 (cache)   <- old answer, TTL not over
t=31  app.test        192.0.2.99 (server via udp, ttl 30)
t=0   new.test        NXDOMAIN (server via udp, ttl 60)
t=20  new.test        NXDOMAIN (cache)   <- negative answer still cached
t=61  new.test        192.0.2.55 (server via udp, ttl 30)
t=0   big.test TXT    804-byte TXT rdata (server via udp->tcp, ttl 30)
server saw {'udp': 5, 'tcp': 1}
```

[Download dns_cache_demo.py](/examples/networking/dns_cache_demo.py). It uses the reserved `.test` names and documentation addresses and never leaves the loopback interface.

## Failure trace

| What the application sees | What it could mean | Where to look |
| --- | --- | --- |
| "Name or service not known" at once | Negative answer, cached or fresh | Ask the same resolver again; look at the SOA TTL in the answer |
| A long pause, then failure | Resolver unreachable or answers dropped; bounded retries, then another server | The resolver address in your host configuration; fallback order |
| The same failure keeps repeating briefly after the fix | A resolver is caching the resolution failure (RFC 9520: at least 1 second, at most 5 minutes) | Retry after a few minutes; ask a different resolver |
| Old address after a change | A cache layer still within the TTL, or a client holding a connection | Remaining TTL in the answer; whether the program re-resolves |
| Works for some users, not others | Different resolvers hold different cache states | Compare answers from each resolver |
| Truncated or empty large answer | TC bit set, TCP fallback blocked | Whether TCP to the resolver is allowed |

Typical commands on a host you control are `dig NAME` (shows the remaining TTL) and `resolvectl query NAME` on systems that have systemd-resolved. I did not run them for this lesson; they send queries to whatever resolver your host is configured with.

<details class="knowledge-check">
<summary>You publish a record that was missing a minute ago and your own laptop still says the name does not exist. What explains that, and what do you do?</summary>

A negative answer was cached, either by the stub or by the recursive resolver, for the SOA-derived negative TTL. The record exists; the cache has not yet expired. Wait for that TTL, or flush the cache you control. For future launches, avoid probing a name before it is published and keep the zone's negative TTL short.

</details>

**Takeaway:** a DNS answer is a cached statement with an expiry, non-existence is cached too, and since RFC 9520 resolution failures are cached for a bounded time as well. Plan changes around TTLs, and do not expect DNS alone to move live connections.

## References

[^note-dns]: Background for this lesson: the existing [DNS note](/notebook/dns/) and [Follow One Request](/system/learn/follow-one-request/).
[^book-resolution]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.3.1 Name Service (DNS), "Name Resolution"](https://book.systemsapproach.org/applications/infrastructure.html), read 2026-10-23. Project reports CC BY 4.0. Local server, root referral, caching, and TTL.
[^rfc8767]: IETF, [RFC 8767, Serving Stale Data to Improve DNS Resiliency](https://www.rfc-editor.org/rfc/rfc8767), abstract and introduction: resolvers may keep data past TTL expiry when authoritative servers cannot be reached.
[^rfc1035-ttl]: [RFC 1035, Domain Names - Implementation and Specification](https://www.rfc-editor.org/rfc/rfc1035), the TTL field of a resource record: the time interval the record may be cached.
[^book-dig]: Peterson and Davie, §9.3.1, the `dig www.cs.princeton.edu` example in "Name Resolution": a CNAME plus an A record with TTL 60.
[^rfc2308-ttl]: [RFC 2308, Negative Caching of DNS Queries (DNS NCACHE)](https://www.rfc-editor.org/rfc/rfc2308), §3 and §5: the SOA record in the authority section carries the TTL, the minimum of the SOA TTL and its MINIMUM field.
[^rfc2308-other]: RFC 2308, §7 "Other Negative Responses" and §7.1 "Server Failure (OPTIONAL)": the original rule, since updated by RFC 9520.
[^rfc9520]: IETF, [RFC 9520, Negative Caching of DNS Resolution Failures](https://www.rfc-editor.org/rfc/rfc9520), December 2023, abstract, §3.1 Retries and Timeouts and §3.2 Caching. It updates RFC 2308, whose §7.1 made server-failure caching optional.
[^rfc1035-udp]: RFC 1035, §2.3.4 (UDP messages 512 octets or less) and §4.2.1 (longer messages are truncated and the TC bit is set).
[^rfc6891]: [RFC 6891, Extension Mechanisms for DNS (EDNS(0))](https://www.rfc-editor.org/rfc/rfc6891), §6.2.3: the requestor's UDP payload size, with values below 512 treated as 512; without the extension the limit is 512 bytes.
[^rfc7766]: [RFC 7766, DNS Transport over TCP - Implementation Requirements](https://www.rfc-editor.org/rfc/rfc7766), §1 and §5: resolvers and servers must support both UDP and TCP.
[^rfc8484]: [RFC 8484, DNS Queries over HTTPS (DoH)](https://www.rfc-editor.org/rfc/rfc8484): the `application/dns-message` media type (§6); §5.1 says servers SHOULD assign an explicit freshness lifetime, which MUST be less than or equal to the smallest TTL in the Answer section (equal is RECOMMENDED).
