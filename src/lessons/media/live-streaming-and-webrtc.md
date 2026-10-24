---
title: "Live streaming and WebRTC"
subtitle: "Segmented live video scales like cached files but runs seconds behind. WebRTC runs close to real time, but a peer connection is not a broadcast system."
description: "Compare segment-based live streaming (HLS and DASH) with WebRTC: how a live playlist moves, what signaling, ICE, STUN, and TURN actually provide, why group calls commonly use a selective forwarding unit, and where each approach fails."
readingTime: "7 min"
---

"Live" covers two different problems. In a **broadcast**, one source reaches a large audience, and a delay of several seconds is acceptable. In an **interactive call**, a few people talk to each other, and delay must be small. The design for one does not carry over to the other.

## Live over HTTP segments

A live HLS stream looks like on-demand HLS, with a moving window. The encoder keeps cutting new segments, and the playlist lists only the recent ones. Segments have sequence numbers, and old ones are removed from the playlist as new ones are added. A removed segment must stay available for at least the segment's duration plus the longest playlist duration, so players that are slightly behind can still fetch it.[^rfc8216-live] The player reloads the playlist to find new segments: after waiting at least one target duration if the last load changed, or half a target duration if it did not.[^rfc8216-reload]

Delay comes from this structure. In the baseline RFC 8216 model, a segment is published only once it is complete, and players usually start a few segments behind the newest. With hypothetical numbers of 6-second segments and a player starting three segments back, the viewer is about 18 seconds behind, before encoding and CDN time. Shorter segments reduce delay but mean more requests and more playlist reloads. Low-latency extensions change this: the HLS 2nd Edition draft adds Partial Segments, smaller pieces published at the live edge before their parent segment is complete.[^hls-bis] That is an optional extension of the model, not something every HLS player or origin supports, and the draft is still a work in progress.

The payoff is scale. Each viewer is an ordinary HTTP client fetching cached files, and Media Source Extensions notes that live DASH supports far more client connections than WebRTC, though it has latency and is not suited to real-time communication.[^mdn-mse] Only the playlist changes quickly, so give it a short cache lifetime and segments a long one. See [HTTP caching](/system/learn/http-caching-and-revalidation/). Failures are visible but mild: if the encoder stops, the playlist stops advancing and players eventually stall or give up.

Xu notes the differences for live in the YouTube design: stricter latency, less need for parallelism, and error handling that cannot take long.[^xu1-live]

## WebRTC: connectivity first

WebRTC sends media between **peers**, but peers must first find each other. They exchange an **offer** and **answer** over a **signaling** channel that the application provides, using SDP descriptions of media formats, plus network addresses called ICE candidates.[^mdn-conn] SDP describes the session. It is metadata, not media.[^mdn-proto]

ICE tries candidate paths until one works. A STUN server tells a peer the public address it appears to have, which becomes a candidate; it does not promise a complete diagnosis of the NAT or a working path.[^mdn-proto][^rfc8445] If no direct path works, for example behind a restrictive NAT, a TURN server relays the media, which adds overhead and is used only when needed.[^mdn-proto] An application can also configure the connection's `iceTransportPolicy` to `"relay"`, so only relayed candidates are considered even where a direct path would work.[^mdn-rtc] Candidates are normally UDP, with TCP as a fallback when UDP is blocked.[^mdn-conn]

A working ICE result means one thing: **two endpoints can exchange packets.** It does not decide who may join, because your signaling must authorize that. It also provides no multi-party routing, no recording, and no way to reach many viewers.

## Many participants: the SFU

With direct connections only (a full mesh), every participant sends a separate copy to every other, and uplink load grows with the group. MDN says it is not efficient or scalable for a sender to generate and send multiple streams to many recipients, and that the most common approach is an intermediary **selective forwarding unit** (SFU).[^mdn-proto] Each client sends its media to the SFU, and the SFU forwards streams to the others. With simulcast (several versions of one stream) or scalable coding (layers in one stream), it can forward a suitable quality to each recipient.[^mdn-proto] The SFU is a common choice, not the only one: a tiny group can use a mesh, and a server that decodes and mixes streams into one (often called an MCU) is another design, at a different compute cost. That comparison is this lesson's own summary.

The SFU becomes the capacity limit: every subscriber is a live session it must send to. Adding viewers adds server connections and bandwidth, unlike cached segments. WebRTC can serve larger audiences by running many SFUs and forwarding between them, but this takes capacity planning and money, and no protocol rule caps the audience at a particular number. Many systems instead keep a small interactive group on WebRTC and repackage the stream into segments for a large audience, trading seconds of delay for cacheable scale. That is a design choice, not a rule.

| | Segmented live (HLS/DASH) | WebRTC through an SFU |
| --- | --- | --- |
| Delay | Seconds, set by segment length | Aimed at interactive use |
| Viewer connection | HTTP requests for cacheable files | A live session per participant |
| Scales by | Cache and CDN capacity | SFU connections and bandwidth |
| Failure looks like | Playlist stalls | Connection drops and must be re-established |

After a drop, rejoin through signaling again and re-check permission. See [connections, presence, and reconnects](/system/learn/connections-presence-and-reconnects/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/live-delivery-paths.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/live-delivery-paths.svg" width="960" height="540" loading="lazy" alt="Two paths. Top: an encoder produces segments, a playlist window slides, a CDN caches files, and many players reload the playlist and fetch segments. Bottom: two peers use a signaling server for offer, answer, and candidates, STUN to learn addresses, and TURN as a relay if no direct path works; a group of peers sends through an SFU that forwards streams." />
  </a>
  <figcaption>Segments are pulled by many players through a cache. WebRTC needs signaling, ICE, and often a server in the media path.</figcaption>
</figure>

<details class="knowledge-check">
<summary>A team wants a webinar for 50,000 viewers using WebRTC, reasoning that "ICE works, so any viewer can connect." What is wrong with the reasoning, and what would you change?</summary>

ICE only finds a network path between two endpoints, and TURN may be needed to relay it. It does not provide the capacity to send a live session to 50,000 viewers. Some SFU or cascade of SFUs would have to hold and feed every one of them, which is possible but costly. Whether to pay for that depends on the delay the audience needs. If a few seconds is acceptable, keep WebRTC for the presenters and any live Q&A, and repackage the stream into segments served from a CDN for the audience. Check authorization for the signaling path and for the segment URLs separately.

</details>

## Take it with you

Segmented live trades delay for cacheable scale; low-latency extensions shrink the delay but are optional. WebRTC trades server capacity for low delay. ICE, STUN, and TURN establish a packet path between peers only. A group call usually uses an SFU, and a large audience needs scaled forwarding or a segmented delivery path.

## References

[^rfc8216-live]: Pantos, R. and May, W., "HTTP Live Streaming," RFC 8216 (IETF, informational, 2017), Section 6.2.2, https://www.rfc-editor.org/rfc/rfc8216.txt, read for this lesson. Supports live playlists removing old segments, media sequence numbers, and segments remaining available for the segment duration plus the longest playlist duration.
[^rfc8216-reload]: RFC 8216, Section 6.3.4, same URL, read for this lesson. Supports the client reloading a live playlist, waiting at least the target duration after a change and half of it otherwise.
[^mdn-mse]: Mozilla Developer Network, "Media Source Extensions API," https://developer.mozilla.org/en-US/docs/Web/API/Media_Source_Extensions_API, read for this lesson. Supports live DASH having latency and not suiting real-time communication while supporting far more client connections than WebRTC.
[^mdn-conn]: Mozilla Developer Network, "WebRTC connectivity," https://developer.mozilla.org/en-US/docs/Web/API/WebRTC_API/Connectivity, first part read for this lesson. Supports the need for a signaling channel, the offer and answer exchange of SDP, ICE candidates, and UDP preferred with TCP as a fallback.
[^mdn-proto]: Mozilla Developer Network, "Introduction to the protocols used by WebRTC," https://developer.mozilla.org/en-US/docs/Web/API/WebRTC_API/Protocols, read for this lesson. Supports ICE using STUN and TURN, STUN discovering a public address, TURN relaying with overhead, SDP as session metadata, the SFU as the most common approach to multiparty because one sender to many is not efficient or scalable, and simulcast and scalable video coding.
[^rfc8445]: Keränen, A., Holmberg, C., and Rosenberg, J., "Interactive Connectivity Establishment (ICE)," RFC 8445 (IETF, 2018), https://www.rfc-editor.org/rfc/rfc8445.txt, terminology and candidate-gathering overview read for this lesson. Supports server-reflexive candidates coming from STUN or TURN and relayed candidates from TURN.
[^mdn-rtc]: Mozilla Developer Network, "RTCPeerConnection() constructor," https://developer.mozilla.org/en-US/docs/Web/API/RTCPeerConnection/RTCPeerConnection, read for this lesson. Supports the `iceTransportPolicy` option, including `"relay"` considering only relayed candidates.
[^hls-bis]: Pantos, R., Ed., "HTTP Live Streaming 2nd Edition," Internet-Draft draft-pantos-hls-rfc8216bis-22 (1 May 2026; a work in progress, intended Informational, not an RFC), Section 3.2, https://www.ietf.org/archive/id/draft-pantos-hls-rfc8216bis-22.txt, read for this lesson. Supports Partial Segments being published at the live edge earlier than their parent segment, and the baseline cost that a segment cannot be distributed until fully encoded and packaged.
[^xu1-live]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 14, "Design YouTube," PDF p. 242 (the PDF has no printed page numbers). Supports live streaming having a higher latency requirement, lower parallelism needs, and time-sensitive error handling.
