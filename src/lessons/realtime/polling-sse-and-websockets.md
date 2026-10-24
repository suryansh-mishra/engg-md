---
title: "Polling, SSE, and WebSockets"
subtitle: "Pick a transport by who starts each exchange, then add the delivery bookkeeping that none of them supplies."
description: "Compare short polling, long polling, server-sent events, and WebSockets, and design an id-and-retention scheme so a dropped connection does not silently lose updates."
readingTime: "7 min"
---

A web page normally gets new data only by asking for it.[^mdn-sse] To learn about a change sooner, it can ask repeatedly, hold a request open, or keep a channel open. These choices differ in who starts each exchange and in what is remembered when the channel breaks.

## Four ways to learn about a change

**Short polling** sends a request on a timer and gets an empty reply when nothing changed. Cost is set by the interval, not by how often data changes: 1,000,000 clients polling every 10 seconds make 100,000 requests per second even when nothing happens (illustrative numbers), and a change can wait nearly a full interval.[^longpoll]

**Long polling** has the server hold the request until an event or a timeout, after which the client immediately asks again. Between one response and the next request the server has no open request to answer. An event in that gap must be kept and found through a cursor on the next request, or it is lost.[^longpoll]

**Server-sent events (SSE)** keep one HTTP response open with the `text/event-stream` type. The browser's `EventSource` reconnects by itself after a break, waiting the `retry` interval, and sends the last `id` it dispatched in a `Last-Event-ID` header.[^sse-spec] Over HTTP/1.x, browsers commonly cap SSE at 6 connections per browser and domain; that is a browser limit, not part of the SSE protocol, and HTTP/2 lifts it.[^mdn-sse]

**WebSockets** upgrade an HTTP connection to a two-way message channel. The protocol defines frames, ping and pong control frames, and a closing handshake.[^rfc6455]

| | Short poll | Long poll | SSE | WebSocket |
| --- | --- | --- | --- | --- |
| Direction | Client asks | Client asks, server delays | Server to client | Both |
| Idle cost | One request per interval | One held request | One held response | One open connection |
| Resume position | Your cursor | Your cursor | `Last-Event-ID` header, you supply replay | Not defined |
| Reconnect | Next poll | Next request | Automatic in `EventSource` | Application opens a new connection, with backoff[^rfc6455] |

## Alive is not delivered

A successful socket write may only mean the bytes were buffered by the library or operating system; it is not proof that the peer's kernel received them. Even a TCP acknowledgment shows kernel receipt, not that the application handled them, and after a broken connection the sender cannot tell how much was processed. TCP deduplication also covers a single connection only, so retransmitting after a reconnect can duplicate data.[^tcp] See [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [TCP](/notebook/tcp/).

A ping and pong pair shows that the peer's WebSocket endpoint answered. It does not show that any business message was stored or acted on.[^rfc6455] Survival across a dropped connection needs application state.

## A resume scheme

1. Append each event to a retained log and assign a stream-scoped, increasing id before pushing it.
2. Push the id with the event. The client records the last id it has *handled*, not merely received. Process events serially, or advance the cursor only across a contiguous completed prefix. If events 41, 42, and 44 completed but 43 failed, the cursor is 42; using the maximum completed id (44) would skip 43.
3. `EventSource` is not that cursor. Its last event ID string is set when an event is *dispatched*, before your asynchronous handler finishes, and the automatic `Last-Event-ID` header carries that dispatch position.[^sse-spec] To resume from your own cursor, close the `EventSource` and create a new one with the cursor in the URL (for example `?since=42`) that the server honors, because automatic reconnect reuses the old URL. Alternatively, use `fetch` with a streamed response body and your own header, and implement reconnect and parsing yourself. The specification defines only what the client sends; whether the server can replay is your design.[^sse-spec]
4. The server replays every retained event after that id, then continues live, with no gap between the two. Replaying and then blindly subscribing loses events appended in between. Either tail the durable log by position until you are caught up and keep tailing it, or subscribe and buffer first, then replay up to a cutoff and drop buffered ids at or below it. The client also drops any id at or below its cursor, because replay and live pushes can overlap.
5. If the first needed event (cursor + 1) is no longer retained, the server signals a resync and the client reloads a snapshot. The server can track `trimmed_through`, the highest id it has deleted, and resume only when the cursor is at least that value.

Retention is bounded, and a consumer whose position points at deleted history misses messages, so resume needs both a stored position and retained data.[^offsets]

**Checked example.** The log retains ids 100 to 160, so `trimmed_through` is 99. A client whose last handled id is 130 receives 131 to 160, which is 30 events. A client at 99 needs 100, which exists, so it replays all 61 events. A client at 97 needs 98, which was removed, so replaying from 100 would skip 98 and 99 silently. It must resync.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/sse-reconnect-and-resume.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/sse-reconnect-and-resume.svg" width="960" height="540" loading="lazy" alt="Sequence between client, server, and retained log. Events 42 and 43 are appended to the log; push of 42 arrives, push of 43 is lost when the connection drops; the client reconnects with Last-Event-ID 42, the server reads later ids from the log and replays 43. A dashed box says a resync is needed if the first needed id, the step 5 id plus one, is no longer retained." />
  </a>
  <figcaption>The reconnect header only names a position. Replay works because the server kept the events after it, and the position should be the one your application finished handling.</figcaption>
</figure>

## Choosing

Use SSE for server-to-client notifications over ordinary HTTP, WebSockets when the client also sends frequent messages, and long polling as a fallback where intermediaries cannot hold a stream. Whichever you pick, re-check authorization on every connect; [Connections, presence, and reconnects](/system/learn/connections-presence-and-reconnects/) covers reconnects.

The browser `WebSocket` API has no backpressure. If messages arrive faster than the page processes them, it buffers them in memory or saturates the CPU, so a producer needs its own flow control.[^mdn-ws] The related design questions are in [Queue lag and backpressure](/system/learn/queue-lag-and-backpressure/) and [Task queues and event logs](/system/learn/task-queues-and-event-logs/).

<details class="knowledge-check">
<summary>Knowledge check: an EventSource reconnects with Last-Event-ID 120, but the server's oldest retained event is 130. Why must the server not simply continue from 130?</summary>

Events 121 to 129 are the first ones the client needs, and they are gone (the first retained event is 130), so continuing from 130 would hide a gap and the client would believe it was fully caught up. The server should signal a resync, for example by sending a snapshot and the stream position that goes with it (a cursor of 129 would have been valid), and the client should discard its assumption of continuity.

</details>

**Takeaway:** the transport decides who can start a message, not whether it arrived. Give events durable ids, keep a bounded log, let clients resume by position, and resync when the position has expired.

## References

[^mdn-sse]: MDN Web Docs, ["Server-sent events"](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events) and ["Using server-sent events"](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events/Using_server-sent_events), read 23 Oct 2026. A page traditionally requests data; the `text/event-stream` format, `event`, `data`, `id`, and `retry` fields; comment lines as keep-alive; the connection is restarted by default after it closes; the limit of 6 connections per browser and domain when not using HTTP/2, which MDN describes as a browser limit.
[^longpoll]: J. Loreto et al., [RFC 6202, "Known Issues and Best Practices for the Use of Long Polling and Streaming in Bidirectional HTTP"](https://www.rfc-editor.org/rfc/rfc6202) (Informational, 2011), sections 2.1 and 2.2, pp. 4-5. Short-polling resource use depends on acceptable latency; long polling answers on an event or timeout; the server cannot send between a response and the next request, so maximal latency exceeds three network transits.
[^sse-spec]: WHATWG, [HTML Living Standard, section 9.2 "Server-sent events"](https://html.spec.whatwg.org/multipage/server-sent-events.html), read 23 Oct 2026, 9.2.3 processing model and 9.2.4 `Last-Event-ID` header. Reconnect after a delay equal to the reconnection time, with optional extra backoff; the client sends its last event ID string in `Last-Event-ID`; HTTP 204 tells a client to stop reconnecting. The last event ID string is set when an event is dispatched, before application handling completes. The specification defines no server-side retention.
[^rfc6455]: I. Fette and A. Melnikov, [RFC 6455, "The WebSocket Protocol"](https://www.rfc-editor.org/rfc/rfc6455) (2011), section 5.5.2-5.5.3, p. 37 (Ping and Pong as keepalive or responsiveness checks), and section 7.2.3, p. 44. The protocol defines framing, control frames, and closure; message ids, acknowledgments, or replay are not among them, which is the lesson's reading of the specification's frame definitions.
[^mdn-ws]: MDN Web Docs, ["WebSocket API (WebSockets)"](https://developer.mozilla.org/en-US/docs/Web/API/WebSockets_API) and ["WebSocket: bufferedAmount"](https://developer.mozilla.org/en-US/docs/Web/API/WebSocket/bufferedAmount), read 23 Oct 2026. The `WebSocket` interface does not support backpressure and can fill memory or the CPU; `bufferedAmount` counts bytes queued by `send()` and not yet transmitted.
[^tcp]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, "Unreliable Networks / The Limitations of TCP," printed pp. 348-349 (PDF pp. 372-373). A TCP acknowledgment shows kernel receipt, not application handling; after a broken connection the amount processed is unknown; TCP deduplication applies to one connection.
[^offsets]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Consumer offsets / Disk space usage," printed p. 498 (PDF p. 522), and ch. 13, "Pushing state changes to clients," printed pp. 558-559 (PDF pp. 582-583). A consumer resumes from a recorded offset; a consumer whose offset points to a deleted segment misses messages; the same technique applies to devices as small subscribers.
