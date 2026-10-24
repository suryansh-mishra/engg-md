---
title: "Follow one request"
subtitle: "Three roles handle one read, and each step can fail."
description: "Trace GET /books/42 through client, application, and database roles, see why a database cache hit still leaves the database on the request path, and give the handler an explicit response for each outcome."
readingTime: "5 min"
---

A browser sends `GET /books/42`. Which software handles it, in what order, and what can go wrong before a reply comes back?

> **Assumptions for this lesson:** one application, one PostgreSQL database, a read-only public catalog, no application cache, and a new connection from the browser. These are teaching assumptions, not a deployment recommendation.

## Three roles

The **client** asks. The **application** decides how to answer. The **database** stores and queries the data. These are software roles, not three machines. The application is a server to the browser and a client of PostgreSQL, and both can run on one host or on separate hosts connected over TCP/IP.[^postgres]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable request sequence diagram">
  <a href="/images/lessons/foundations/request-path-overview.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the request sequence diagram at full size">
    <img src="/images/lessons/foundations/request-path-overview.svg" alt="Sequence diagram. Step 0: the client resolves the name and opens a secure channel to the application. Step 1: the client sends GET /books/42. Step 2: the application sends a SELECT to the database. Step 3: the database returns one row, from a cached page or from disk. Step 4: the application returns 200 OK with a JSON body. A note says a page-cache hit still crosses the application-to-database arrow." width="840" height="380" loading="lazy" />
  </a>
  <figcaption>Figure 1. Step 0 bundles name lookup and connection setup, which the protocol notes cover.</figcaption>
</figure>

Step 0 happens before any request: [DNS](/notebook/dns/) turns `catalog.example` into an address, then [TCP](/notebook/tcp/) and [TLS](/notebook/tls/) set up the connection. Step 1 is the [HTTP](/notebook/http/) request:

```http
GET /books/42 HTTP/1.1
Host: catalog.example
Accept: application/json
```

An HTTP request carries a method, a target, headers, and sometimes a body.[^http] It says nothing about how the book is stored. The application routes the path to a handler, which treats `42` as a row identifier and builds the query.

## A cache hit does not remove the database

PostgreSQL does not just open a file. It parses the query, plans it, and executes the plan, and its buffer manager can answer from a page already in memory instead of reading storage.[^internals] That makes the query cheaper, not optional. The application still sent a query and still waits for the reply, so the database remains a dependency of every request, and its failures are the application's failures.

## Give each outcome a path

A single success arrow hides most of the handler's job. Each outcome needs a defined response.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable handler outcome flowchart">
  <a href="/images/lessons/foundations/handler-outcomes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the handler outcome flowchart at full size">
    <img src="/images/lessons/foundations/handler-outcomes.svg" alt="Flowchart. If the id is not a positive integer, return 400 without querying. Otherwise query the database. If the query did not complete, return 503. If it completed and found no row, return 404. If it found a row, return 200 with JSON." width="840" height="540" loading="lazy" />
  </a>
  <figcaption>Figure 2. A failed query is a dependency problem, not proof that the book does not exist.</figcaption>
</figure>

On success the handler replies:

```http
HTTP/1.1 200 OK
Content-Type: application/json

{"id":42,"title":"A Field Guide to Rain"}
```

The book is invented for this lesson. The three failures answer different questions:

| Status | Meaning in this handler | Who must act |
| --- | --- | --- |
| `400` | The id is not a positive integer; the database was never asked. | Caller fixes the request. |
| `404` | The query completed and no row matched. | Nobody: the answer is "no such book". |
| `503` | The query could not complete, for example the database is unreachable. | Operator, or caller retries later. |

Returning `404` for a failed query would tell the caller the book does not exist when the application never found out. Returning one generic error for all three hides who has to act.

The lesson stops where the application sends its reply. Whether that reply arrives is a separate question, covered in [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

<details class="knowledge-check">
<summary>The database connection fails while the handler runs the query. Which status should it return, and why not 404?</summary>

`503`. The query did not complete, so the application has no evidence about the book. `404` would assert that the lookup finished and found nothing.

</details>

**Takeaway:** a request crosses three roles, and the database stays on the path even on a cache hit. Decide the response for each outcome before adding anything else. What the application does during the database call is the subject of [What a server does while it waits](/system/learn/server-work-and-waiting/).

## References

[^postgres]: PostgreSQL documentation, ["Architectural Fundamentals," §1.2](https://www.postgresql.org/docs/current/tutorial-arch.html). Client and server roles, a web server acting as a database client, roles on separate hosts, remote connections over TCP/IP.
[^http]: MDN, ["An overview of HTTP"](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Overview), "Requests" and "Responses." Method, target, headers, and optional body in a request; status code and optional body in a response.
[^internals]: Alex Petrov, Database Internals, ch. 1, "DBMS Architecture," printed pp. 9-10 (PDF pp. 29-30). Query processing, optimizer and plan, execution engine, and the storage engine's buffer manager caching data pages in memory.
