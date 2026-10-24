---
title: "HTTP"
description: "What a method's idempotency promises, what it does not, and how conditional requests catch the rest."
readingTime: "9 min"
---

The definition warns against blindly retrying a non-idempotent method. The converse is the common mistake: assuming that an *idempotent* method such as `PUT` is therefore safe under concurrency. It is safe to repeat; it is not safe to race. This page runs both situations against a small server and shows the header that closes the gap.

## How it works: a request is a claim about a resource, and the response may be lost

HTTP/1.1 sends a start line, headers, an empty line, and a body whose length is known from headers. In the toy server below the framing rule is only `Content-Length`. The full rule set is longer: `Transfer-Encoding` takes priority over `Content-Length`, a response to `CONNECT` that succeeds turns the connection into a tunnel where the length no longer applies, and request messages are never delimited by closing the connection.[^deep-http-framing] A parser that knows only one rule is the first place real interoperability and security bugs hide.

Method semantics are separate from framing. `PUT` replaces the target resource's state, and the method is **idempotent**: the intended effect of several identical requests is the same as that of one. The specification stresses that this property applies to what was requested, so a server may still log every attempt, and it lets a client resend after a communication failure before the response was read.[^deep-http-idempotent] Nothing in it covers a *different* request that arrives in between.

For that you need a precondition. A response can carry an entity tag, an opaque version label for the current representation. A later `PUT` with `If-Match` names the version it believes it is replacing, and the server must refuse with `412 Precondition Failed` if the tag no longer matches. The specification names this use: preventing the "lost update" problem when several user agents act on one resource.[^deep-http-ifmatch]

<figure class="lesson-figure">
  <a href="/images/terms/http.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/http.svg" width="960" height="440" loading="lazy" alt="Two panels show clients A and B reading entity tag v1 and then each sending a PUT. In the unconditional panel both PUTs return 200 and B's body replaces A's silently. In the If-Match panel A's PUT returns 200 and changes the tag to v2, and B's PUT carrying If-Match v1 returns 412 Precondition Failed, so B must re-read, merge and retry." /></a>
  <figcaption>The same two writers. An unconditional PUT lets the later one erase the earlier one, while If-Match v1 turns the second write into an error that B can act on.</figcaption>
</figure>

## Read the code: a toy origin and four orderings

[http.c](/examples/terms/http.c) forks a miniature HTTP/1.1 origin holding one document at `/doc`, then plays two clients, A and B, over real loopback connections. It implements only `GET`, `PUT` and `If-Match`, frames bodies with `Content-Length` only, and uses one connection per request. It is not a conforming server. A demo-only header, `X-Demo-Drop-Reply`, tells it to apply a `PUT` and close without answering, which stands in for a lost response. The toy handles one connection at a time, so the check and the update below cannot interleave. A real origin has to make a strong `If-Match` check and the update atomic (a lock, or a compare-and-swap on the stored version), or two writers holding the same tag can both pass the check. The precondition check is this:

```c
if (header_value(head, "If-Match", cond, sizeof cond) && strcmp(cond, etag) != 0) {
    respond(fd, 412, "Precondition Failed", doc);
} else {
    snprintf(doc, sizeof doc, "%s", body);
    if (!header_value(head, "X-Demo-Drop-Reply", drop, sizeof drop)) respond(fd, 200, "OK", doc);
}
```

Build and run it with `cc -std=c11 -Wall -Wextra -Werror -o http http.c && ./http && rm http`. It needs a POSIX system and a C compiler, and sets a 20-second alarm. Repeated runs on macOS (Darwin arm64) printed the following and exited 0. The tag value is a hash of the content and is the same in every run.

```text
1. same PUT twice: 200 then 200, same ETag: yes, document: A-edit
2. A and B both read "3ddc94d8", both PUT unconditionally: 200, 200; document: B-edit
3. same race with If-Match "3ddc94d8": A gets 200, B gets 412; document: A-edit
4a. A's reply was lost, B then wrote, A retried unconditionally: status 200; document: A-edit
4b. A's reply was lost, B then wrote, A retried with If-Match: status 412; document: B-edit
OK
```

Line 1 is idempotency doing its job: same request twice, same final state. Line 2 is the same method with two *different* writers, and both got 200, though only B's edit survived. Line 3 changes one header and the loser is told. Lines 4a and 4b are the retry case: A's first reply was lost, so A resent. An unconditional retry (4a) silently overwrote B's newer edit with A's old text, even though PUT is idempotent. With `If-Match` (4b) the retry failed and B's edit survived.

Note what 4b does *not* tell A. A's `412` would also appear if A's own lost write had been applied, because that write changed the tag. So A cannot read the status as "it did not happen." A `GET` shows the *current* state of the resource, not who put it there: the same content can have been written by someone else, and different content can mean A's write was applied and then overwritten later. If A needs to know whether *its* attempt ran, it needs a durable record such as an operation ID or idempotency key with a way to look up the result. If A only needs the resource to end up in the desired state, it can re-read, compare with what it wants, and re-apply with the new tag.[^deep-http-ifmatch]

## Failure case: three things a PUT response is not

- **Not concurrency control.** As shown, idempotency says nothing about interleaving. Conditions (`If-Match` on the tag, or a version in the body) are the mechanism.
- **Not a cache entry.** Responses to `PUT` are not cacheable, and a successful `PUT` that passes through a cache invalidates the stored responses for that URI.[^deep-http-put] A client must not expect its next `GET` to be served from the `PUT` response, and an intermediary should not hold the old copy afterward.
- **Not proof of time.** A cached response's `Age` is the cache's estimate of how long ago the origin generated or validated it, and a cache can derive an "apparent age" from its own clock minus the origin's `Date`; when clocks differ, the two estimates disagree, and the cache's initial age is the larger of them.[^deep-http-age] Do not subtract `Date` from the local time and call it the resource's age.

A proxy has a stricter rule than a client: it must not automatically retry a non-idempotent request.[^deep-http-idempotent] That is why idempotency keys matter even where a method is nominally safe to retry.

| Property | Answers | Mechanism |
| --- | --- | --- |
| Safe | Does the request intend to change state? | Method semantics (`GET`) |
| Idempotent | Is repeating it equal to once? | Method semantics (`PUT`, `DELETE`), or a key for `POST` |
| Protected from concurrent writers | Did someone change it since I read it? | `If-Match` / version check |

## Related mechanisms

[HTTP semantics and message framing](/networking/http-semantics-and-message-framing/) covers the full body-length rules that this toy skips, and [HTTP caches, CDNs and revalidation](/networking/http-caches-cdns-and-revalidation/) explains `Age` and conditional `GET`. The experiments [http_framing_demo.py](/examples/networking/http_framing_demo.py) and [http_cache_demo.py](/examples/networking/http_cache_demo.py) run those cases. The retry reasoning belongs with [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), and [idempotency](/notebook/idempotency/) is the general idea this page applies to one method.

<details class="knowledge-check">
<summary>A client sends <code>PUT /doc</code> with <code>If-Match: "v1"</code>. The connection dies before a response arrives. The client retries with the same header and receives 412. What are the possible explanations, and what should the client do next?</summary>

Either another writer changed the resource, or the first request was applied (changing the tag to something other than "v1") and only the reply was lost. The 412 cannot distinguish these. A `GET` shows the current state, not who produced it, so the client cannot tell from it which explanation holds. Matching content does not prove its first attempt ran, because another writer could have written the same content. Different content does not prove it never ran, because a later write could have overwritten it. If the question is "did my attempt apply?", it needs a durable operation or result lookup (an operation ID or idempotency key). If the goal is only the desired final state, the client re-reads, merges, and retries with the new tag, or stops when the state already matches what it wants.

</details>

## Takeaway

Idempotency makes a repeated request harmless to the *same* writer. Conditional requests, with a version the server checks, make the race between different writers visible. Retry freely only what is idempotent, add `If-Match` where two writers can collide, and after a conflict, re-read the current state and treat it as state, not as proof of what happened to your request.

## References

[^deep-http-framing]: IETF, [RFC 9112](https://www.rfc-editor.org/rfc/rfc9112#section-6.3), §6.3 "Message Body Length": the ordered rules for determining body length; a 2xx response to CONNECT switches to a tunnel and Content-Length is ignored; Transfer-Encoding overrides Content-Length; a request is never delimited by connection close. The program implements only a Content-Length subset, as stated in its header comment.
[^deep-http-idempotent]: IETF, [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110#section-9.2.2), §9.2.2 "Idempotent Methods": the definition, the note that servers may have non-idempotent side effects such as logging, permission to retry after a failure before the response is read, SHOULD NOT automatically retry non-idempotent methods without a means to know it is safe, and the stricter rule for proxies.
[^deep-http-ifmatch]: IETF, [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110#section-13.1.1), §13.1.1 "If-Match": most often used with state-changing methods to prevent accidental overwrites by parallel user agents, the "lost update" problem; the server's 412 behaviour is in §13.2 "Evaluation of Preconditions."
[^deep-http-put]: IETF, [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110#section-9.3.4), §9.3.4 "PUT": responses to PUT are not cacheable; a successful PUT through a cache invalidates stored responses for the target URI, as specified in RFC 9111 §4.4 "Invalidating Stored Responses."
[^deep-http-age]: IETF, [RFC 9111](https://www.rfc-editor.org/rfc/rfc9111#section-4.2.3), §4.2.3 "Calculating Age": Age is the cache's estimate of seconds since the origin generated or validated the response; apparent_age = max(0, response_time − date_value); corrected_age_value adds the response delay to Age; the initial age is the larger of the two. Date is defined in RFC 9110 §6.6.1.
