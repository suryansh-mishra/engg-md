---
title: "Distributed identifiers"
subtitle: "Generating unique IDs without a central counter, and what each scheme quietly assumes."
description: "Compare database counters, UUIDv4, UUIDv7, and a snowflake-style layout by coordination, ordering, index behaviour, and the clock and uniqueness assumptions each depends on."
readingTime: "7 min"
---

When many servers create records, an ID must be unique without every insert asking one place for the next number. Each scheme that avoids that coordination replaces it with an assumption: random bits are good, clocks behave, or machine numbers were assigned without overlap.

## The options

| Scheme | Coordination | Ordering | What it assumes |
| --- | --- | --- | --- |
| Central `auto_increment` | Every insert asks one database | Increasing | That database stays available |
| Step by *k* across *k* databases | Fixed server count | Not time-ordered across servers | Changing server count is rare |
| UUIDv4 | None | None | A good random source |
| UUIDv7 | None | Roughly by creation time | Reasonable clocks and a good random source |
| Snowflake-style | Unique machine IDs across concurrent lifetimes and restarts | By timestamp, then machine, then sequence | Unique worker IDs; the generator never reissues a (timestamp, sequence) pair |

The step-by-*k* design (each of *k* servers adds *k* to its previous ID) scales inserts but gives IDs that do not rise with time across servers and handles adding or removing servers poorly. A single ticket server is simple but a single point of failure.[^xu-id]

## UUIDs from RFC 9562

A UUID is 128 bits, written as hex groups of 8-4-4-4-12. The RFC highlights that UUIDs need no central authority and suit distributed generation, whereas auto-increment across a network adds coordination.[^rfc-a]

- **UUIDv4** is 122 random bits plus 4 version and 2 variant bits.
- **UUIDv7** starts with a 48-bit Unix-millisecond timestamp, followed by version, variant, and 74 other bits that may be random or include a counter. Time-ordered values sort as raw bytes and give better database index locality than random v4 values, which scatter inserts across a B-tree.
- **UUIDv8** is vendor-specific; do not assume its uniqueness.[^rfc-a]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/id-bit-layouts.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/id-bit-layouts.svg" width="960" height="540" loading="lazy" alt="Bit layouts drawn to scale: UUIDv4 with 122 random bits, UUIDv7 with a 48-bit millisecond timestamp, and a 64-bit snowflake-style ID with 41-bit timestamp, datacenter, machine, and sequence fields." />
  </a>
  <figcaption>The timestamp field is what buys sortability, and what makes clocks part of the correctness story.</figcaption>
</figure>

Uniqueness here is practical, not absolute. The RFC says global uniqueness cannot be guaranteed without shared knowledge, though practical uniqueness is achievable, and it advises weighing the cost of a collision. Use a cryptographically secure random source. Clocks can move backward, so a generator must decide what to do; it must not knowingly return duplicates, and may fail or wait if overrun. Store UUIDs as 16-byte binary, not text.[^rfc-b]

Two cautions from the RFC's security section: a UUID is not a security capability, so do not rely on it being hard to guess, and an embedded timestamp reveals creation time.[^rfc-c]

## A snowflake-style layout

Xu's chapter designs a 64-bit ID as an interview exercise: 1 sign bit, 41 bits of milliseconds since a chosen epoch, 5 datacenter bits, 5 machine bits, and 12 sequence bits. Take timestamp 1000 ms, datacenter 3, machine 5, sequence 7:

`(1000 << 22) | (3 << 17) | (5 << 12) | 7 = 4,194,717,703`

Capacity follows from the field widths: 2^12 = 4,096 IDs per millisecond per machine, and 2^41 − 1 ms, about 69.7 years from the epoch. If a machine exhausts its sequence, it must wait for the next millisecond. The datacenter and machine IDs are set at startup and an accidental change can cause conflicts.[^xu-id]

The assumptions matter. If two machines share an ID pair, they will generate duplicates. That includes overlapping lifetimes: a replacement process that reuses a live worker's pair, or a restart that reuses its own pair within the millisecond of the last issued ID with the sequence reset to 0, can repeat an ID even when the clock never moved backward. If machine 6's clock runs 2 ms behind machine 5's, its ID created later in real time, with timestamp 999, is *smaller* than machine 5's ID at 1000. So the ordering is by each generator's clock, not true causal or real-time order. And if a clock steps backward, the generator can repeat an earlier (timestamp, sequence) pair. Xu notes clock synchronization matters.[^xu-id]

A safe generator therefore needs one of these: persist the last timestamp and sequence and resume above them; assign each worker ID to only one live process at a time, reusing it only after a quiet period longer than the last timestamp issued; or refuse to issue until time passes the last timestamp. Waiting is one rollback strategy, not the only one. RFC 9562 also allows reusing the last timestamp and incrementing the counter, or returning an error, which keeps IDs unique at the cost of a timestamp that no longer matches the clock.[^rfc-b]

<details class="knowledge-check">
<summary>Your orders table uses UUIDv4 primary keys and inserts slow as the index grows. What does UUIDv7 change, and what does it not change?</summary>

Its leading timestamp makes new keys cluster near the end of the index, improving locality. It does not make IDs secret, does not give a trustworthy cross-server order, and adds dependence on clocks.

</details>

## Take it with you

Choose by what you need: uniqueness only, rough time order, or a compact numeric key. Then write down the assumption you bought: random source, clock behaviour, or ID assignment.

## References

[^xu-id]: Xu, A., *System Design Interview*, supplied PDF, Ch. 7 "Design a Unique ID Generator in Distributed Systems," PDF pp. 110–116 (printed page numbers not reliably visible in the supplied copy). Supports the step-by-k and ticket-server drawbacks, the 64-bit layout, field widths, startup assignment, 41-bit and 12-bit limits. The worked ID, the 69.7-year figure, and the clock-skew example are my own arithmetic and reasoning.
[^rfc-a]: Davis, K., Peabody, B., and Leach, P., "Universally Unique IDentifiers (UUIDs)," RFC 9562 (2024), Sections 2, 4, 5.4, 5.7, 5.8. https://www.rfc-editor.org/rfc/rfc9562.html
[^rfc-b]: RFC 9562, Sections 6.1, 6.2, 6.8, 6.9, 6.11, 6.13 (clock rollback and overrun, monotonic error checking, uniqueness limits, random source, sort order and index locality, binary storage). https://www.rfc-editor.org/rfc/rfc9562.html
[^rfc-c]: RFC 9562, Section 8 "Security Considerations" (UUIDs are not security capabilities; embedded timestamps leak creation order). https://www.rfc-editor.org/rfc/rfc9562.html
