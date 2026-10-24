---
title: "Back-of-the-envelope estimates"
subtitle: "Turn stated assumptions into rates, bytes, and capacity, and keep estimates separate from measurements."
description: "Chain explicit assumptions with units into average and peak request rates, bandwidth, and storage, and know what such an estimate leaves out."
readingTime: "7 min"
---

An estimate cheaply answers a scale question: closer to 10 requests per second or 10,000, a gigabyte or a terabyte? It is only as good as its written assumptions. Every input below, for an illustrative library service, is an assumption, not a measurement.

## Chain assumptions with units

Start from the decision the number informs, then multiply step by step, writing the unit at each step. Interview-preparation guidance describes this the same way: do the calculation to check whether a design fits its scale constraints, and write down assumptions.[^xu] Rounding is acceptable when precision is not the point, provided assumptions are written down and units labeled.[^xu]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/estimation-chain.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/estimation-chain.svg" width="960" height="540" loading="lazy" alt="Two vertical chains of arithmetic. Traffic: 50,000 members times 6 reads is 300,000 reads per day, 3.5 per second on average, 11 per second at peak, about 222 kilobytes per second. Storage: 10,000 reservations per day over 3 years is 10.95 million rows, 745 megabytes of heap, 1.40 gigabytes with indexes, about 4.0 gigabytes to provision." />
  </a>
  <figcaption>Each arrow is one assumption or unit conversion that can be challenged separately.</figcaption>
</figure>

## Average is not peak

300,000 reads per day is 300,000 / 86,400 = 3.5 reads per second on average. Traffic is not spread evenly, so choose a peak rule and state it. Here, assume 40% of the day's reads fall in one 3-hour window: 120,000 / 10,800 s = 11 reads per second, 3.2 times the average. The 40% is a guess to replace with measured traffic. An average over a day can hide bursts that dominate capacity planning, because a service must handle the burst, not the average.[^sre-slo][^xu]

| Quantity | Average | Peak (assumed rule) |
| --- | --- | --- |
| Catalog reads | 3.5 per second | 11 per second |
| Reservations (10,000 per day) | 0.12 per second | 0.37 per second |

Compare this with a capacity limit from [Concurrency and capacity](/system/learn/concurrency-and-capacity/): if a read costs 5 ms of CPU on 4 cores, those cores can do 800 per second at full utilization, and 11 per second is about 1.4% of that. The estimate does not prove the design works. It shows that, under these assumptions, request rate is unlikely to be the first constraint, so look next at data size, queries, and failure behavior.

## Bytes, bits, and what a row costs

Label every unit. Memory and storage use bytes; network links are usually quoted in bits per second, so 222 KB/s of 20 KB responses is 222 × 8 = 1.78 Mbit/s.[^xu] Mixing the two is a common eight-fold error.

For storage, "payload" is not the size on disk. Suppose each reservation holds 40 bytes of data. PostgreSQL stores rows in 8 kB pages, each with a page header, a 4-byte item pointer per row, and a fixed row header of 23 bytes on most machines, which is followed by padding so that user data starts at an aligned offset.[^pg-page] Taking a 24-byte header gives 24 + 4 + 40 = 68 bytes per row. Over 10,000 × 365 × 3 = 10.95 million rows, the data is 438 MB, but the heap is about 745 MB. Assume two indexes cost 60 bytes per row (an assumption to check) and the total is 128 bytes per row, or 1.40 GB. Two copies with 30% free space is 2.80 / 0.7 ≈ 4.0 GB. Write-ahead log and backups are extra. A payload-only multiplication, like the book's hypothetical media-storage exercise, leaves out replication and overhead, so it understates what must be provisioned.[^xu]

To replace the assumption with evidence, load sample rows and ask the database: `pg_total_relation_size` reports a table's size including its indexes and TOAST data.[^pg-admin]

## Old latency tables show relative cost

Published tables of "latency numbers every programmer should know" give relative magnitudes, such as memory being far faster than disk. The version in the interview book is dated to 2010, and the book notes that some numbers are outdated as computers become faster.[^xu] Use such tables to compare operations in kind, not as current figures for your hardware or network. Measure those yourself.

**One useful question:** the library expects 10,000 reservations per day and applies the same 40%-in-3-hours peak rule. What peak write rate does that give, and what is missing from the estimate?

<details class="knowledge-check">
<summary>Show answer</summary>

4,000 / 10,800 s ≈ 0.37 writes per second. Missing: whether the peak rule matches real traffic, retries (a client retrying after a timeout adds writes), write amplification from indexes and logging, and bursts shorter than the 3-hour window. The estimate gives a scale, not a guarantee.

</details>

## Takeaway

An estimate is a chain of labeled assumptions and unit conversions that tells you the scale of a decision. Separate average from peak, bits from bytes, and payload from on-disk and replicated size, then replace guesses with measurements as soon as they exist.

## References

[^xu]: Alex Xu, System Design Interview: An Insider's Guide, second edition, supplied PDF (no printed folio verified; PDF page positions are 1-based). Ch. 2, "Back-of-the-envelope estimation": pp. 35 and 40 (bits versus bytes, labeling units); p. 40 (rounding and approximation are acceptable, write down assumptions); pp. 36–37 (latency table dated to 2010 and partly outdated, still useful for relative comparisons); p. 39 (hypothetical, "for this exercise only" QPS and media-storage example with an average-to-peak factor of 2; it multiplies payload only). Ch. 3, "Propose high-level design and get buy-in": p. 44 (do back-of-the-envelope calculations to evaluate whether a blueprint fits scale constraints). Only the guidance is used; every number in this lesson is original.
[^sre-slo]: Betsy Beyer et al., Site Reliability Engineering, ["Service Level Objectives"](https://sre.google/sre-book/service-level-objectives/), "Indicators in Practice." Supports that an average rate can hide bursts (a constant 100 requests per second versus 200 requests in alternating seconds have the same average).
[^pg-page]: PostgreSQL documentation, ["Database Page Layout"](https://www.postgresql.org/docs/current/storage-page-layout.html). Supports the 8 kB default page size, a 4-byte item pointer per row, a fixed row header of 23 bytes on most machines, and user data beginning at an offset that is a multiple of the platform's MAXALIGN. The 24-byte aligned header (assuming 8-byte alignment) and the index sizes in the text are this lesson's assumptions.
[^pg-admin]: PostgreSQL documentation, ["System Administration Functions"](https://www.postgresql.org/docs/current/functions-admin.html). Supports that `pg_total_relation_size` returns a table's total disk space, including indexes and TOAST data.
