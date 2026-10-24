---
title: "DNS"
description: "Why resolving a name is discovery, not proof the target is reachable."
---

DNS, the Domain Name System, maps names to data so a client knows where to connect. The best-known record type is A, an IPv4 address, but a name can also have AAAA, CNAME, MX, TXT, NS, and other records, and DNS is not only an address book for web hosts.[^rfc1035] Answers are cached, in the browser, the operating system, and resolvers, each for a time to live (TTL) the record's owner chose, so repeat lookups are often fast and some clients keep using an old address after it changes.[^rfc2181] [^dns] A successful answer is discovery, not reachability: it means only that the name has data. It does not mean a server is listening at the address, that the application is healthy, or that the next [TCP](/notebook/tcp/) connection will succeed. Those are learned when the connection and the request are attempted.

[^rfc1035]: P. Mockapetris, [RFC 1035, "Domain Names - Implementation and Specification"](https://www.rfc-editor.org/rfc/rfc1035.html), §3.2.2 (record TYPE values) and §3.2.1 (TTL as the caching interval); [RFC 1034](https://www.rfc-editor.org/rfc/rfc1034.html) for the model.
[^rfc2181]: R. Elz and R. Bush, [RFC 2181, "Clarifications to the DNS Specification"](https://www.rfc-editor.org/rfc/rfc2181.html), §8 (TTL semantics).
[^dns]: Roberto Vitillo, Understanding Distributed Systems, ch. 4, "Discovery," printed pp. 35-37 (PDF pp. 37-39): hostname resolution through browser and resolver caches (printed pp. 35-36), and caching with TTLs that some clients do not enforce (printed p. 37).
