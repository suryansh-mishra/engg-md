---
title: "Crawling and indexing pipelines"
subtitle: "A crawler decides which URLs to fetch and how fast, then hands clean, deduplicated content to the indexer."
description: "How a crawler's frontier, robots.txt handling, politeness, deduplication, and trap defenses feed an indexing pipeline, and why robots.txt is neither access control nor permission to copy content."
readingTime: "7 min"
---

A search engine cannot rank pages it has not fetched. A **crawler** starts from seed URLs, downloads pages, extracts links, and repeats. The **indexing pipeline** takes the downloaded content, parses it, analyzes the text, and builds the [postings](/system/learn/inverted-indexes-and-postings/) that queries read.

## The loop

Alex Xu's crawler design has these components: a URL frontier, an HTML downloader with a DNS resolver, a content parser, a "content seen?" check, content storage, a link extractor, a URL filter, and a "URL seen?" check.[^xu] The content parser is kept separate because parsing inside the crawl workers would slow crawling.[^xu]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/crawler-pipeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/crawler-pipeline.svg" width="960" height="540" loading="lazy" alt="Seed URLs feed a URL frontier, then a fetcher and a parser. Content flows to a content-seen check, a content store, and an indexer. Links flow through a link extractor, URL filter, and URL-seen check back to the frontier." />
  </a>
  <figcaption>Two loops: content flows toward the index, and discovered links flow back to the frontier after filtering and deduplication.</figcaption>
</figure>

## The frontier: priority and politeness

The frontier holds URLs waiting to be fetched. Xu describes **front queues** that manage priority and **back queues** that manage politeness. Each back queue holds URLs from one host and is served by one worker, with a delay between downloads.[^xu] Politeness matters because many rapid requests to one site can overload it. With an illustrative 2-second delay, one worker fetches at most 30 pages per minute from that host, and fewer once download time is included. Recrawling can follow a page's update history or prioritize important pages.[^xu] The frontier can hold hundreds of millions of URLs, so Xu proposes mostly disk storage with in-memory buffers.[^xu]

## robots.txt: rules, not security

RFC 9309 defines the Robots Exclusion Protocol. Its rules are requests to crawlers and are "not a form of access authorization", and listing a path in the file exposes it.[^rfc] The rules are also not permission to copy or republish content, a separate question of licensing and law that the protocol does not address.

Suppose a site serves:

```
User-agent: *
Disallow: /private/
Allow: /private/press/
```

The most specific matching rule wins, meaning the one with the most octets, and allow wins ties. No matching rule means allowed, and `/robots.txt` itself is implicitly allowed.[^rfc] So `/private/press/q3.html` matches both rules and the 15-octet Allow beats the 9-octet Disallow. `/private/notes.html` is blocked, and `/about/` is allowed.

Failure handling is specified too. If fetching `robots.txt` returns a 4xx status, the file is treated as unavailable and the crawler may access anything. If it returns 5xx or is otherwise unreachable, the file is undefined and the crawler must assume complete disallow. That rule has a bounded exception: if the file stays undefined for a reasonably long period (the RFC's example is 30 days), the crawler may treat it as unavailable or keep using a cached copy. A crawler may also choose a stricter policy, such as continuing to disallow. Caches should not be used for more than 24 hours unless the file is unreachable.[^rfc] Xu also caches the file to avoid repeated downloads.[^xu]

A well-behaved crawler also keeps to what it is authorized to fetch. Pages behind a login or an agreement are not fair game because they were reachable; respect for authorization is a separate requirement from robots rules.

## Duplicates, traps, and noise

| Problem | Defense | Limit |
|---|---|---|
| Same content under many URLs | Compare content hashes or checksums[^xu] | Exact hashes miss pages that differ by one byte |
| Already-seen URLs | Hash set or Bloom filter[^xu] | A Bloom filter can report a new URL as seen and skip it, but never the reverse |
| Spider traps, such as endless `/foo/bar/foo/bar/…` paths | Maximum URL length, manual exclusion[^xu] | No one-size-fits-all detector exists[^xu] |

Xu cites research that about 29% of pages are duplicates.[^xu] That figure is a source claim and not a property of your target sites.

## Handing off to the index

The indexer needs parsed text, a stable document ID (usually the canonical URL), and metadata such as fetch time. Keep the raw or parsed content in storage. When the analyzer changes, you can then rebuild the index without refetching, a procedure covered in [Search index synchronization](/system/learn/search-index-synchronization/).

## Failure boundaries

- A crawler that ignores per-host queues can degrade the target site, even without malicious intent.
- A stale robots cache can fetch newly disallowed paths.
- Crawling gives you a snapshot. Content deleted at the source stays in your index until recrawled or purged.
- Deduplication by hash removes exact copies only.

<details class="knowledge-check">
<summary>Knowledge check: robots.txt has <code>Disallow: /docs/</code> and <code>Allow: /docs/public/</code>. May a crawler fetch <code>/docs/public/a.html</code> and <code>/docs/draft.html</code>?</summary>

It may fetch `/docs/public/a.html`, because the Allow match (13 octets) is more specific than the Disallow (6 octets). It may not fetch `/docs/draft.html`, which matches only the Disallow. If `/robots.txt` returned a 503, the crawler would have to start by treating everything as disallowed. Only after a long outage (the RFC's example is 30 days) may it fall back to a cached copy or treat the file as unavailable, and it may choose a stricter policy instead.

</details>

**Takeaway:** a crawler is a scheduler with manners: prioritize, throttle per host, honor robots rules and authorization, deduplicate, and pass clean content on.

## References

[^xu]: Alex Xu, *System Design Interview – An Insider's Guide*, vol. 1 (2nd ed.), Chapter 9 "Design a web crawler" (PDF pp. 132–150 read; printed page numbers are not visible in the extracted copy). Components, front and back queues, hybrid frontier storage, robots.txt caching, hashing for content, Bloom filter or hash table for URLs, 29% duplicate figure, spider traps, and recrawl strategies. The 2-second delay and the 30 pages per minute figure are the lesson's own illustration.
[^rfc]: M. Koster et al., ["Robots Exclusion Protocol", RFC 9309](https://www.rfc-editor.org/rfc/rfc9309.html). Section 1 (not access authorization), 2.2.1 and 2.2.2 (matching, most specific, allow wins ties, implicit allow of /robots.txt), 2.3.1.3 and 2.3.1.4 (4xx versus 5xx/unreachable handling, including the MAY options after a long, e.g. 30-day, outage), 2.4 (cache duration), and 3 (security considerations). The example file and match results are the lesson's own application of those rules.
