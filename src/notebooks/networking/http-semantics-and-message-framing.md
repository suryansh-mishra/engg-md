---
title: "HTTP semantics and message framing"
subtitle: "HTTP semantics say what a request means; framing says where a message ends. Mixing them up causes truncation bugs, unsafe retries, and request smuggling."
description: "Separate HTTP/1.1 method and status semantics from message framing: safe and idempotent methods, redirects, Content-Length versus chunked bodies, close-delimited responses, and how framing disagreements become smuggling, with a runnable parser."
readingTime: "10 min"
---

An HTTP exchange answers two independent questions. **Semantics:** what does this method on this resource mean, and what does the status code tell the client to do? **Framing:** how many bytes belong to this message, so the next one starts in the right place? Semantics live in RFC 9110 and apply to every HTTP version. Framing is version-specific; this lesson covers HTTP/1.1 (RFC 9112), where messages are text headers on a byte stream, and the [application protocols section](/networking/#application-protocols) of this course continues with how HTTP/2 and HTTP/3 change it. For the product-level view, see the [HTTP notebook](/notebook/http/) and [Follow one request](/system/learn/follow-one-request/).

## Semantics: methods and status codes

The book introduces the request line, headers and operations such as GET and POST.[^book-http] RFC 9110 adds the properties that matter in production:

- A **safe** method is one whose defined semantics are essentially read-only. A server may still write a log line; what matters is that the client did not ask for a state change.[^rfc9110-safe]
- An **idempotent** method has the same intended effect whether applied once or many times. PUT, DELETE and the safe methods are idempotent; POST is not by default.[^rfc9110-idem] The practical consequence: when a connection dies before a response arrives, a client may automatically retry an idempotent request, but "SHOULD NOT" retry a non-idempotent one unless it knows the request is actually safe to repeat.[^rfc9110-idem] A proxy must not automatically retry non-idempotent requests.

Idempotent describes the *intended effect*, not the response: a retried DELETE may return 404 the second time. It also does not make a retry harmless in a concurrent history: if client A's PUT is retried after client B has written a newer value, the replayed older PUT overwrites B's write. A conditional request, such as `If-Match` with the entity tag the client last saw, lets the server refuse the stale write with 412 instead.[^rfc9110-cond]

The first digit of a status code is the class: 1xx informational, 2xx success, 3xx redirection, 4xx client error, 5xx server error. A client must understand the class of a code it does not recognize and treat it like the `x00` code of that class.[^rfc9110-status] Redirects have their own wrinkles. A 302 says the resource is temporarily elsewhere, and for historical reasons a client *may* change a POST to a GET on the follow-up; 307 exists for when the method must be preserved.[^rfc9110-302] Whether a 302 can be cached is a separate question, answered in the [caching lesson](/system/learn/http-caching-and-revalidation/) rather than assumed from the word "temporary".

## Framing: where does the body end?

TCP gives HTTP a byte stream with no message boundaries, so each HTTP message must carry its own. RFC 9112 §6.3 orders the rules a recipient applies; Figure 1 shows a simplified ladder for ordinary messages.[^rfc9112-length] It leaves out branches the RFC includes: a successful response to `CONNECT` switches the connection into a tunnel and ignores `Content-Length` and `Transfer-Encoding`, and a `Transfer-Encoding` whose final coding is *not* `chunked` has different rules for requests (reject with 400 and close) and responses (read until the connection closes). Treat the figure as the common path, not as the complete algorithm.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable ladder diagram of the HTTP/1.1 body-length rules">
  <a href="/images/notebooks/networking/http1-body-length.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the HTTP/1.1 body-length ladder at full size">
    <img src="/images/notebooks/networking/http1-body-length.svg" width="900" height="460" loading="lazy" alt="A simplified ordinary-message ladder, leaving out CONNECT tunnels and a final transfer coding other than chunked. Six questions in order: no-body responses end at the blank line; both Transfer-Encoding and Content-Length is an error; chunked reads to the zero chunk; a valid Content-Length reads exactly N bytes and early end of stream means incomplete; a request with neither has no body; a response with neither is read until the connection closes and truncation is invisible." />
  </a>
  <figcaption>Figure 1. HTTP/1.1 body-length rules, applied top to bottom. Original simplified diagram of the ordinary-message rules in RFC 9112 §6.3.</figcaption>
</figure>

Three framings cover almost every real message:

1. **Content-Length.** The sender states the byte count up front. If the stream ends early, the recipient knows the message is incomplete.
2. **Chunked.** For bodies of unknown size, each chunk is a hexadecimal size, the data, and a CRLF, ending with a zero-size chunk and an optional trailer section.[^rfc9112-chunked] The sender can keep the connection open afterward, and the recipient knows the message is whole.
3. **Close-delimited.** A *response* with neither header runs until the server closes the connection. The RFC notes the weakness: the recipient cannot distinguish a truncated response from a complete one.[^rfc9112-length]

Two parsing rules are about safety, not convenience. A recipient must anticipate huge hexadecimal chunk sizes and avoid integer overflow, so cap every length you parse.[^rfc9112-chunked] And if a message carries both `Transfer-Encoding` and `Content-Length`, the RFC says Transfer-Encoding overrides, flags it as a likely smuggling or splitting attempt, and requires intermediaries to remove the Content-Length before forwarding; an invalid Content-Length is an unrecoverable error.[^rfc9112-length]

## Why disagreement is dangerous

Request smuggling works because two HTTP parsers in sequence, for example a proxy and an origin server, disagree about where one request ends. Whatever the first one considers body, the second may parse as a new request, so a hidden request slips past policy enforced at the front.[^rfc9112-smuggle] The RFC tightened framing requirements specifically to reduce this. The defensive rule is simple: be strict, reject ambiguous framing, and never guess.

Framing also interacts with connection reuse. A client that is sending a body should watch for an early error response and stop transmitting; either side may close a connection at any time, and a client may race a new request against a server's idle close.[^rfc9112-fail] Over TLS, two different mechanisms detect different problems. TLS closure alerts give a *secure close*: after a valid `close_notify`, the receiver knows no more data will arrive on that connection. HTTP length or chunk framing says whether a particular message is complete. If the transport instead reports an unexpected end of stream with no closure alert, an attacker or fault may have truncated the data; RFC 9112 §9.8 says to examine the HTTP framing, treat a message as complete only if its `Content-Length` bytes or terminal zero chunk arrived, and note that a response framed only by connection close is complete only if a valid closure alert was received.[^rfc9112-integrity] Strict TLS closure helps detect an unclean close, but only framing tells you where messages end.

## What I ran

`http_framing_demo.py` is a tiny incremental request parser with a header cap (checked even when the blank line is present), a body cap and strict rejection rules for bad chunk sizes, missing chunk CRLF and unsupported transfer codings. It is an explicitly nonconforming subset: requests only, no response framing, `CONNECT`, folding or trailer fields. It never trusts how bytes arrive. Actual output on macOS, Python 3.14, loopback only, exit 0 (it exits nonzero if a demonstration misbehaves):

```text
-- part 1: same bytes, two arrival patterns --
all at once   : [('POST', '/orders', b'hello world'), ('GET', '/health', b'')] leftover 0
byte by byte  : [('POST', '/orders', b'hello world'), ('GET', '/health', b'')] leftover 0
identical     : True
rejected      : both Transfer-Encoding and Content-Length: treat as an error (RFC 9112 6.3)
rejected      : invalid Content-Length
rejected      : unsupported transfer coding (this subset accepts only a lone chunked)
rejected      : bad or oversized chunk size
rejected      : chunk data is not followed by CRLF
rejected      : header section too large

-- part 2: two parsers, one message with both Content-Length and Transfer-Encoding --
parser A (uses Content-Length) sees 1 request(s): ['POST /']
parser B (uses chunked)        sees 2 request(s): ['POST /', 'GET /admin']

-- part 3: Content-Length promised 100 bytes, the server closes after 40 --
declared 100, received 40 bytes before EOF -> incomplete: True
```

Part 2 is a model: two parsers that each ignore a different header disagree about the same bytes, and a second request appears out of the body of the first. Part 3 uses a real socket on `127.0.0.1` with an OS-chosen port.

[Download http_framing_demo.py](/examples/networking/http_framing_demo.py)

## Failure trace

| Observation | Likely cause | Check |
| --- | --- | --- |
| Client reads fewer bytes than `Content-Length`, then EOF | Server or proxy closed mid-body | Treat as failed, not as a short success |
| Response ends cleanly but is cut short, no length header | Close-delimited body truncated | Require a length or chunking for anything that matters |
| 400 from a proxy for a request that works direct | Conflicting or invalid framing headers | Inspect both `Content-Length` and `Transfer-Encoding` |
| Duplicate side effect after a dropped connection | Non-idempotent request retried | Add an idempotency key; do not blind-retry POST |
| Unexpected request appears in logs behind a proxy | Framing disagreement between proxy and origin | Reject ambiguous messages at the front |

<details class="knowledge-check">
  <summary>A client sends POST /charge and the connection resets before any response. Is it safe to retry? What would make it safe?</summary>
  <p>Not by default. POST is not idempotent, so the request may already have been applied; the client cannot tell. It becomes safe when the server's design makes repeats harmless, for example when the request carries an idempotency key the server deduplicates, or when the client can check what happened before retrying. That is the semantic rule from RFC 9110, and it is separate from framing, which only tells you the response never completed.</p>
</details>

**Takeaway:** Decide meaning from the method and status, and decide message boundaries from explicit length or chunking. Reject ambiguous framing, cap every parsed length, and treat an early EOF on a length-delimited message as a failure.

## References

[^book-http]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.1.2 World Wide Web (HTTP)](https://book.systemsapproach.org/applications/traditional.html#world-wide-web-http) (request messages, response messages, TCP connections), read 2026-10-23. Project reports CC BY 4.0.
[^rfc9110-safe]: IETF, [RFC 9110 HTTP Semantics, §9.2.1 Safe Methods](https://www.rfc-editor.org/rfc/rfc9110#name-safe-methods), June 2022.
[^rfc9110-idem]: IETF, [RFC 9110, §9.2.2 Idempotent Methods](https://www.rfc-editor.org/rfc/rfc9110#name-idempotent-methods), June 2022.
[^rfc9110-status]: IETF, [RFC 9110, §15 Status Codes](https://www.rfc-editor.org/rfc/rfc9110#name-status-codes), June 2022.
[^rfc9110-302]: IETF, [RFC 9110, §15.4.3 302 Found](https://www.rfc-editor.org/rfc/rfc9110#name-302-found), June 2022.
[^rfc9110-cond]: IETF, [RFC 9110, §13.1.1 If-Match](https://www.rfc-editor.org/rfc/rfc9110#name-if-match) and §13.2 (preconditions; 412 Precondition Failed), June 2022.
[^rfc9112-length]: IETF, [RFC 9112 HTTP/1.1, §6.3 Message Body Length](https://www.rfc-editor.org/rfc/rfc9112#name-message-body-length), June 2022.
[^rfc9112-chunked]: IETF, [RFC 9112, §7.1 Chunked Transfer Coding](https://www.rfc-editor.org/rfc/rfc9112#name-chunked-transfer-coding), June 2022.
[^rfc9112-smuggle]: IETF, [RFC 9112, §11.2 Request Smuggling](https://www.rfc-editor.org/rfc/rfc9112#name-request-smuggling), June 2022.
[^rfc9112-fail]: IETF, [RFC 9112, §9.5 Failures and Timeouts](https://www.rfc-editor.org/rfc/rfc9112#name-failures-and-timeouts), June 2022.
[^rfc9112-integrity]: IETF, [RFC 9112, §11.3 Message Integrity](https://www.rfc-editor.org/rfc/rfc9112#name-message-integrity) and [§9.8 TLS Connection Closure](https://www.rfc-editor.org/rfc/rfc9112#name-tls-connection-closure), June 2022.
