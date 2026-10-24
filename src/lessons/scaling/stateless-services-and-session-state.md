---
title: "Stateless services and session state"
subtitle: "Make any server able to handle any request by moving remembered state somewhere shared."
description: "What a stateless web tier means, why server-local sessions block scaling out and failure handling, and what moving state to a shared store costs."
readingTime: "6 min"
---

A stateless server keeps no client data from one request to the next, so any server in the pool can handle any request. That property is what lets you add, remove, and replace servers freely. The remembered data does not vanish; it moves somewhere else, and that place has to be designed.

## The problem with state in the server

A stateful server remembers client data between requests. Suppose a bakery's pre-order site keeps each shopper's cart in the memory of whichever server first saw them. User A's cart lives on server 1, so every request from A must reach server 1; a request that lands on server 2 finds no cart.[^xu-stateful]

The usual fix is a sticky session, where the load balancer pins a client to one server. It works, but it adds overhead, makes adding or removing servers harder, and makes server failures harder to handle.[^xu-stateful] A sticky mapping can also create hotspots, because some sessions are more expensive than others.[^vitillo-sticky]

Consider what a restart does. A deployment replaces server 1, and user A's cart disappears. Not because the cart was important to the server, but because it was the only copy.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/session-state-placement.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/session-state-placement.svg" width="960" height="540" loading="lazy" alt="Two panels. Left: a load balancer must route user A to server 1 because only server 1 holds A's cart; routes to servers 2 and 3 are dashed because they would find no cart. Right: a load balancer may route to any of three servers, each reading and writing carts in one shared session store." />
  </a>
  <figcaption>Moving the cart out of the server removes the routing requirement and adds a dependency.</figcaption>
</figure>

## Move the state, keep the contract

In the stateless design, requests may go to any web server, and each fetches state from a shared data store kept out of the web servers. Xu describes storing session data in persistent storage such as a relational or NoSQL database.[^xu-stateless] An in-memory store with expiry is another common choice; which one fits depends on how costly a lost session is. Alternatively, a client can carry the session itself in a signed token, which shifts the problem to token design; see [Authentication and authorization](/system/learn/authentication-and-authorization/).

This does not make the system stateless. It makes the web tier stateless, and the state now has its own scaling and availability problem. The trade looks like this:

| Choice | Gain | Cost |
| --- | --- | --- |
| State in each server | No extra hop | Pinning, lost state on restart, hard to resize |
| Shared session store | Any server serves any request | An extra network call per request and a shared dependency |

A network call can fail or be slow, so the extra hop is not free.[^ddia-network] Decide in advance what happens when the store is unreachable: fail the request, treat the user as signed out, or continue with a read-only view. All three are defensible; an undecided default is not.

## Smaller details that matter

- **Expire sessions.** A shared store grows without bound unless idle sessions are removed.
- **Keep sessions small.** The store is read on every request; store an identifier and a few fields, not a large object graph.
- **Expect concurrent requests.** Two browser tabs can update the same cart at once. Updating in place from a stale read can drop an item, so make the update atomic or versioned.
- **Stateless does not mean no files or caches.** Local caches and temporary files are fine if losing them only costs time, not correctness.

<details class="knowledge-check">
<summary>A team moves sessions from server memory to a shared store but leaves sticky sessions on. What does the sticky setting still cost, and why might they keep it anyway?</summary>

It still pins clients to servers, so load can be uneven and removing a server still moves its pinned clients. Because the state is now shared, correctness no longer depends on pinning, so removing it is safe. They might keep it temporarily as a local-cache optimization, but then it is an optimization, not a requirement.

</details>

## Take it with you

A stateless web tier lets any server handle any request, which makes scaling out and replacing servers simple. The state moves to a shared store that you must size, expire, and keep available, and you must decide what happens when it is unreachable.

## References

[^xu-stateful]: Xu, A., *System Design Interview: An Insider's Guide* (2nd ed., supplied PDF), Ch. 1 "Stateful architecture," PDF p. 20 (printed page numbers are not reliably visible in the supplied copy). Supports stateful servers remembering client data, requests needing to reach the same server, and sticky sessions adding overhead and complicating scaling and failure handling.
[^xu-stateless]: Xu, *System Design Interview*, Ch. 1 "Stateless web tier" and "Stateless architecture," PDF pp. 20–21. Supports moving session data to persistent storage so any web server can serve any request.
[^vitillo-sticky]: Vitillo, R., *Understanding Distributed Systems* (edition and publisher not verified in the supplied copy), Ch. 14 "Load balancing," printed p. 141 (PDF p. 143). Supports cookie-based sticky sessions and the caveat that they can create hotspots.
[^ddia-network]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 1 "Problems with Distributed Systems," printed p. 20 (PDF p. 44). Supports calls over a network needing to handle failure and being slower than local calls.
