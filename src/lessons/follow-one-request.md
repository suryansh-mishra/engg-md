---
title: "Follow one request"
subtitle: "From browser to database, and back."
description: "Trace a book lookup through DNS, a secure connection, application code, and a database. Learn what each boundary does—and what a timeout cannot tell you."
readingTime: "10 min"
---

You open a bookshop's website and select a book. The page asks the backend for `GET /books/42`. A moment later, a title appears.

That small exchange is our starting point. Before adding caches, queues, or more servers, we need to know **who does the work, who waits, and what counts as success**.

By the end, you should be able to draw a request's path, separate application work from database work, and explain why a missing response does not prove that nothing happened.

> **Our starting model**
>
> A public, read-only book catalog. One application, one PostgreSQL database, no application cache, and no background jobs. We follow a fresh HTTPS connection using HTTP/1.1 over TCP. This is a teaching model, not a recommended deployment for every product.

## 1. Start with three roles

The **client** asks for something. The **application** decides how to answer. The **database** manages the stored data.

These are software roles, not necessarily three machines. The application and database can share a host or run separately. The application acts as a server to the browser and as a client to PostgreSQL.[^postgres]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable request sequence diagram">
  <a href="/images/lessons/follow-one-request/request-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the request sequence diagram at full size">
    <img src="/images/lessons/follow-one-request/request-path.svg" alt="Sequence diagram: the browser resolves a hostname through DNS, establishes TCP and TLS with the application, sends GET /books/42, and receives JSON after the application queries PostgreSQL." width="840" height="520" />
  </a>
  <figcaption>Figure 1. One successful read. DNS discovers an address; it does not relay the HTTP request. Arrows show logical exchanges, not individual packets. Open the image for a larger view.</figcaption>
</figure>

There is deliberately no load balancer or message broker in this picture. A useful first diagram explains the behavior we need; it is not a shopping list of infrastructure.

## 2. Walk the request

### Find an address

The browser needs an IP address for `catalog.example`. **DNS**, the Domain Name System, resolves the hostname to an address. A usable cached answer can avoid another DNS lookup. DNS resolution does not establish that the application is healthy.[^discovery][^guide]

### Establish a secure connection

In our chosen protocol stack, **TCP** provides an ordered byte stream, using acknowledgments and retransmissions to handle problems such as lost packets. It cannot keep a broken network working indefinitely, and a TCP acknowledgment is not proof that application code processed a request.[^tcp][^uncertainty]

**TLS**, Transport Layer Security, protects the connection with encryption and integrity checks and lets the browser verify the server's identity through its certificate. That is different from logging a user into the application.[^tls]

A fresh connection needs setup work. Later requests may reuse an existing connection. Also, HTTPS does **not** always mean TCP: HTTP/3 uses QUIC over UDP. We are keeping that different transport out of this first trace.[^http][^http3]

### Ask the application

Here is the request in HTTP/1.1 form:

```http
GET /books/42 HTTP/1.1
Host: catalog.example
Accept: application/json
```

`GET` is the **method**; `/books/42` is the resource path. The headers describe the request and the desired response format. HTTP defines the exchange; it does not prescribe our database schema or how we implement the lookup.[^http]

The application routes the request to a handler. For this example, the handler accepts positive integer IDs and asks the database for the matching book. That validation rule is our API's design choice, not an HTTP requirement.

### Read the data

For the fixed ID in this example, the query is:

```sql
SELECT id, title
FROM books
WHERE id = 42;
```

Assume `books.id` is a primary key and `title` is text. This is an illustrative query, not a complete application implementation.

The database does more than fetch a file. It parses and plans the query, executes the selected plan, and accesses the necessary data. Its **buffer manager** can supply cached data pages from memory; a query does not necessarily cause a physical storage read. The application still waits for a database result, even when those pages are already in memory.[^internals]

An **index** offers an access path to matching data. The planner decides which plan to use; the mere presence of an index does not guarantee that every query will use it. PostgreSQL's `EXPLAIN` exposes the plan.[^explain]

### Send an answer

If the row exists, our handler encodes it as JSON and sends a successful response:

```http
HTTP/1.1 200 OK
Content-Type: application/json
Cache-Control: no-store

{"id":42,"title":"A Field Guide to Rain"}
```

The book and data are invented for this lesson. The response is a readable excerpt; HTTP framing details are omitted. The browser receives bytes, parses the JSON, and updates the page. Fetching data and rendering the interface are separate steps.[^http]

## 3. Give failures their own paths

A happy-path arrow is not enough to describe a working handler. Our example distinguishes invalid input, a missing book, and an unavailable dependency.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable handler flowchart">
  <a href="/images/lessons/follow-one-request/handler-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the handler flowchart at full size">
    <img src="/images/lessons/follow-one-request/handler-flow.svg" alt="Flowchart: validate a positive integer book ID; return 400 if invalid. Otherwise query PostgreSQL. Return 503 for a temporary database outage, 404 when the lookup succeeds without a row, or 200 with JSON when a row exists." width="840" height="570" loading="lazy" />
  </a>
  <figcaption>Figure 2. An explicit response policy for this example. A failed query is not evidence that the book is missing. Unexpected bugs still need error reporting; they must not be disguised as a successful lookup.</figcaption>
</figure>

The **API contract** is the behavior clients can depend on. Here we choose `400` for an invalid ID, `404` for a successful lookup with no matching book, and `503` when a temporary database outage prevents service. These meanings are consistent with HTTP, but the precise validation and error mapping belong to the API.[^statuses]

| Boundary | What it tells us | What it does **not** establish |
| --- | --- | --- |
| DNS answer | An address was resolved for the name. | The application is reachable or healthy. |
| TCP acknowledgment | The peer's transport layer received bytes. | The handler ran, or a write committed. |
| TLS server verification | The peer authenticated for the expected identity under the client's trust checks. | The caller has permission to read an account. |
| Application response | The application reports an outcome under its API contract. | Every later UI action or background task has completed. |

The distinctions above follow the DNS, transport, TLS, and HTTP references—not four different definitions of “success.”[^discovery][^tls][^http][^uncertainty]

## 4. Find the critical path

The **critical path** is the chain of dependent work that must finish before the client gets its answer. In this example, the application cannot encode the book until the database lookup returns.

Consider this deliberately simplified, sequential trace:

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable latency breakdown diagram">
  <a href="/images/lessons/follow-one-request/latency-budget.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the illustrative latency breakdown at full size">
    <img src="/images/lessons/follow-one-request/latency-budget.svg" alt="A 50 millisecond response timeline: 10 milliseconds outbound network, 4 application handling, 24 database round trip, 2 JSON encoding, and 10 return network. Application CPU time totals 6 milliseconds, not the full 50." width="840" height="310" loading="lazy" />
  </a>
  <figcaption>Figure 3. Invented timings, not benchmarks or service targets. Connections are already established. The database interval includes its network round trip and query execution. Browser rendering is excluded.</figcaption>
</figure>

The client observes **50 ms of response latency**, but our application's CPU work occupies only **6 ms** of this made-up trace: 4 ms handling plus 2 ms encoding. The database does its own work during its interval.

This is why “the request took 50 ms” does not mean “the application used 50 ms of CPU.” Waiting also matters. A request waiting for a dependency can retain limited resources such as a connection, memory, or—depending on the server model—a thread. Enough slow requests can exhaust those resources.[^timeouts]

Before adding servers, ask which interval is growing. Is it connection setup, application work, a database query, or waiting for a free resource? The answer determines what to investigate.

## 5. A timeout means uncertainty

Suppose the application finishes, but its response does not reach the client before the client's **timeout** expires. From the client's side, that can look like an application that never received the request.

The client knows **“I did not receive an answer in time.”** It does not know **“the operation never happened.”** Networks and processes can fail independently; a remote call can complete even when its caller gives up waiting.[^uncertainty]

For our read-only lookup, a retry does not intentionally create another book. Change the operation to `POST /reservations`, however, and a blind retry could create a second reservation. That is why later lessons need **idempotency**: a defined way to repeat an operation without repeating its intended effect. Retries also need limits and backoff so they do not amplify an overloaded dependency.[^timeouts]

> **Keep this distinction**
>
> Transport delivery, application execution, and the client learning the outcome are three different events.

## 6. Check your understanding

Try answering before opening the explanations.

<details class="knowledge-check">
<summary>DNS resolves correctly, but the application is down. Will the book load?</summary>

No. DNS discovery is only one boundary. The subsequent connection or request can still fail.

</details>

<details class="knowledge-check">
<summary>The database serves the row from memory. Did we remove the database from the critical path?</summary>

No. We may have avoided a storage read, but the application still needs the database's query result. A database page-cache hit is not an application result-cache hit.

</details>

<details class="knowledge-check">
<summary>A reservation request times out. Is it safe to assume that no reservation exists?</summary>

No. The operation may have completed without its response reaching the caller. The write API needs an explicit retry and outcome-recovery policy.

</details>

**One small exercise:** redraw Figure 1 with a cache inside the application. Mark the database exchange that a valid cache hit can skip. Then write down how an old cached title could become incorrect. There is no need to select Redis yet.

## Take it with you

Follow the request before choosing infrastructure. Name the roles, the protocol at each boundary, the work on the critical path, and the outcome the caller can actually know.

**Next proposed lesson:** *What does “fast enough” mean?* Turn that request trace into latency, throughput, concurrency, and a measurable requirement.

## References

All prose, examples, and diagrams above are original. References support the technical claims, not the invented bookshop design or timing values. Book page numbers below identify the exact supplied PDFs; the books themselves are not included in this site.

[^postgres]: PostgreSQL documentation, [“Architectural Fundamentals,” §1.2](https://www.postgresql.org/docs/current/tutorial-arch.html). Supports the client/server roles and the fact that the application and database can be on different hosts.
[^discovery]: Roberto Vitillo, *Understanding Distributed Systems*, ch. 4, “Discovery,” printed p. 35; supplied PDF p. 37. Supports name resolution, cached answers, and address discovery before connection setup.
[^guide]: Karan Pratap Singh, [*System Design*, “Domain Name System (DNS)”](https://github.com/karanpratapsingh/system-design#domain-name-system-dns). Supporting overview; protocol details are cross-checked against the more specific references.
[^tcp]: Vitillo, *Understanding Distributed Systems*, ch. 2, “Reliable links,” printed pp. 23–24; supplied PDF pp. 25–26. Supports ordered transport, acknowledgments, retransmissions, and connection setup/reuse.
[^uncertainty]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, supplied edition, ch. 9, “Unreliable Networks” and “The Limitations of TCP,” printed pp. 348–349; supplied PDF pp. 372–373. Supports partial-failure uncertainty, the limited meaning of TCP acknowledgments, and why a timeout does not prove non-execution.
[^tls]: Vitillo, *Understanding Distributed Systems*, ch. 3, “Secure links,” printed pp. 30–34; supplied PDF pp. 32–36. Supports TLS encryption, authentication, integrity, and server certificate verification.
[^http]: MDN, [“An overview of HTTP”](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Overview), especially “Components,” “HTTP flow,” and “HTTP Messages.” Supports requests, responses, connection reuse, and the distinction between retrieving data and displaying a page. The transport discussion here is explicitly limited to HTTP/1.1; see the HTTP/3 reference for the alternative.
[^http3]: MDN, [“HTTP/3”](https://developer.mozilla.org/en-US/docs/Glossary/HTTP_3). Supports QUIC over UDP rather than TCP.
[^internals]: Alex Petrov, *Database Internals*, ch. 1, “DBMS Architecture,” printed pp. 9–10; supplied PDF pp. 29–30. Supports query planning/execution, storage-engine responsibilities, and the buffer manager's page cache.
[^explain]: PostgreSQL documentation, [“Using EXPLAIN,” §14.1](https://www.postgresql.org/docs/current/using-explain.html). Supports query-plan selection, alternative scan methods, and inspecting the selected plan.
[^statuses]: MDN, [“HTTP response status codes”](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status), entries for 200, 400, 404, and 503. Supports the meanings of the status codes; our handler's particular mapping is an example design decision.
[^timeouts]: Amazon Builders' Library, [“Timeouts, retries, and backoff with jitter”](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), especially “Failures Happen,” “Timeouts,” and “Retries and backoff.” Supports held resources, timeout limits, possible side effects despite timeouts, idempotency, and retry amplification.
