---
title: "Video transcoding and adaptive bitrate"
subtitle: "Transcoding makes several renditions of one video, a manifest lists them, and the player, not the CDN, decides which segment to fetch next."
description: "Separate codec, container, segment, manifest, and bitrate; follow an uploaded video through a transcoding pipeline with retries; and see how adaptive bitrate playback works with a CDN that only serves files."
readingTime: "7 min"
---

A phone records a video in whatever format it likes. Viewers use different devices on different networks, so the platform converts the upload into several versions and lets each player pick one while it plays. Four words get confused here, so separate them first.

## Codec, container, segment, manifest

| Term | What it is |
| --- | --- |
| **Codec** | The algorithm that compresses video or audio, such as H.264, VP9, or HEVC. |
| **Container** | The file format that holds encoded video, audio, and metadata, such as `.mp4`.[^xu1-container] |
| **Segment** | A short slice of one version of the video that a player can request on its own over HTTP. |
| **Manifest** | A text file that lists the available versions and where their segments are. |
| **Bitrate** | Bits per second of a version. Higher generally means better quality and needs a faster connection.[^xu1-container] |

A **rendition** is one combination of resolution, bitrate, and codec. The book describes the container as a basket for the streams and the codec as how they are compressed, so "an MP4 file" does not tell you which codec is inside.[^xu1-container]

In HLS, a master playlist lists variant streams, each with a required `BANDWIDTH` and a recommended `CODECS` attribute. Each variant has a playlist of its media segments.[^rfc8216-struct] An example ladder, with hypothetical numbers: 1080p at 5 Mbps, 720p at 3 Mbps, 480p at 1.2 Mbps, 240p at 0.4 Mbps.

## The transcoding pipeline

The book's design splits the original into Group of Pictures (GOP) chunks, each described as independently playable and a few seconds long. A preprocessor stores these chunks and metadata in temporary storage and builds a **DAG** (a graph of tasks) from configuration. A scheduler turns the graph into queued tasks, and workers encode chunks in parallel. Because the chunks are persisted, a failed encode can be retried from them rather than re-uploaded.[^xu1-dag] The book's error handling is to retry recoverable failures a few times and rerun a task on a new worker if its worker dies. A malformed input is not recoverable, so it stops the video's tasks and returns an error.[^xu1-errors]

Two details decide whether those chunks are really independent. First, not every GOP is self-contained: an *open* GOP can refer to frames in the previous one. Cut on closed-GOP boundaries, so each segment starts at a key frame that needs nothing before it. HLS asks the server to divide media at points that decode well, such as key frame boundaries, and says a video segment should carry enough information to initialize a decoder, for example an IDR frame for H.264.[^rfc8216-seg] Second, to let a player switch renditions mid-stream, each variant must present the same content with matching timestamps and the same target duration, and a VOD stream's variants must start at the same media timestamp.[^rfc8216-switch] So encode every rendition with the same segment boundaries. For fragmented MP4, every segment also needs its **initialization segment** (listed with `EXT-X-MAP`), which must exist before any media segment is playable.[^rfc8216-seg]

Retries add a second hazard. A retried or duplicated worker may produce a new copy of the same output. Give every task a stable output key built from the input version, rendition profile, and segment number (for example `video-123/v7/720p/seg-0042`). Publish with a conditional or immutable write, or let a coordinator record one winning attempt with compare-and-set, so a slow stale attempt cannot overwrite a segment the manifest already lists. A persisted input makes a retry possible, but only a stable output key and guarded publication make it idempotent. Encodes need not be byte-identical across attempts, so pick one winner and keep it. See [idempotent consumers](/system/learn/idempotent-consumers/).

Two failure boundaries matter:

- **Partial renditions:** each rendition has many segments, and tasks finish at different times. Publish the manifest only when every segment and initialization segment it names exists. HLS likewise says a segment listed in a playlist must be available for immediate download.[^rfc8216-seg] Otherwise a player requests a segment that returns an error. This ordering is the same idea as [publishing a row after its bytes](/system/learn/direct-uploads-signed-urls-and-multipart/).
- **Cost:** the book notes that a long tail of videos is rarely watched. It suggests serving only the most popular from the CDN, encoding less popular or short videos on demand, and not distributing region-specific videos everywhere.[^xu1-cost] The exact split is a policy choice for your catalog.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/rendition-ladder-and-manifest.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/rendition-ladder-and-manifest.svg" width="960" height="540" loading="lazy" alt="An upload is split into chunks and encoded by workers into three renditions at different bitrates. A manifest lists the renditions. A player reads the manifest, measures its own download speed and buffer, and requests segments from a CDN that only serves files. A downward switch from the high to the middle rendition is shown." />
  </a>
  <figcaption>The pipeline produces renditions and segments. The manifest describes them. Only the player chooses.</figcaption>
</figure>

## Adaptive bitrate is a client decision

In adaptive bitrate (ABR) playback, the player downloads the manifest, picks a rendition, fetches segments one by one, and switches renditions between segments as conditions change. The HLS specification says clients should switch between variant streams to adapt to network conditions.[^rfc8216-struct] One common browser route uses Media Source Extensions, where script controls what to fetch and when; in DASH, that logic lives in the client, so a static file server or CDN can serve the content.[^mdn-mse] It is not the only route: platform-native players can fetch HLS and make the same switching decision without page script. Either way, the client decides.

So the CDN does not route viewers to a rendition. It sees ordinary requests for segment URLs and returns files, like any other cached object. The rendition choice came from the player's measurements: how fast the last segment arrived and how much video is buffered. That has two consequences:

1. Caching is simple, since every segment is an immutable file at a stable URL, and only the manifest may change when new renditions appear. See [HTTP caching](/system/learn/http-caching-and-revalidation/).
2. Quality problems often come from the ladder or the client's rules, not the network. A ladder with a huge jump between rungs makes switching abrupt however fast the CDN is.

The book also separates streaming from downloading: the client loads a little data at a time so playback starts immediately and continues.[^xu1-stream]

<details class="knowledge-check">
<summary>A player on a slow connection keeps stalling at 1080p even though the CDN's hit rate is 99%. Where do you look, and why is "send this user to a lower-quality server" the wrong fix?</summary>

Look at the manifest and the player's switching behavior: whether lower renditions exist, whether their `BANDWIDTH` values are honest, and how the player estimates throughput. A cache hit means segments are served from the edge, but it does not make a 5 Mbps rendition fit a slower link. The CDN does not choose renditions. It returns whichever segment URL the player requests, so the lever is the ladder and the client's selection logic.

</details>

## Take it with you

A video is a codec inside a container, cut at closed key-frame boundaries into segments, described by a manifest, at several bitrates aligned so players can switch. Transcoding is parallel work that can fail by chunk, so persist inputs, key outputs by input version, profile, and segment, and publish them with guarded writes. Publish the manifest only when what it lists is complete. The player adapts by choosing which static segment to fetch next, so a CDN only has to serve files quickly.

## References

[^xu1-container]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 14, "Design YouTube," PDF pp. 228–229 (the PDF has no printed page numbers). Supports the definitions of bitrate, transcoding, and the container as a basket holding video, audio, and metadata with codecs as the compression methods.
[^rfc8216-struct]: Pantos, R. and May, W., "HTTP Live Streaming," RFC 8216 (IETF, informational, 2017), Sections 2, 3, and 4.3.4.2, https://www.rfc-editor.org/rfc/rfc8216.txt, read for this lesson. Supports playlists listing media segments, the master playlist listing variant streams at different bitrates, required `BANDWIDTH` and recommended `CODECS`, and clients switching variants to adapt to network conditions.
[^rfc8216-seg]: RFC 8216, Section 3 (Media Segments, Media Initialization Section, fMP4 `EXT-X-MAP`) and Section 6.2.1 (server dividing media at key frame boundaries; listed segments available for immediate download), https://www.rfc-editor.org/rfc/rfc8216.txt, read for this lesson. Supports the IDR example for H.264, the initialization section, and the fMP4 `EXT-X-MAP` requirement.
[^rfc8216-switch]: RFC 8216, Section 6.2.4 (constraints for Variant Streams to allow seamless switching), https://www.rfc-editor.org/rfc/rfc8216.txt, read for this lesson. Supports same content, matching timestamps, equal target durations, and a common first-segment timestamp for VOD. The open-GOP explanation and the output-key scheme are this lesson's own reasoning, not claims from the RFC or the book.
[^xu1-dag]: Xu, A., *System Design Interview, Volume 1*, Ch. 14, PDF pp. 230–233. Supports GOP splitting into independently playable chunks, the preprocessor, DAG scheduler, workers and temporary storage, and persisted chunks used for retry.
[^xu1-errors]: Xu, A., *System Design Interview, Volume 1*, Ch. 14, PDF pp. 240–241. Supports retrying failed upload and transcoding tasks, rerunning a task on a new worker, and stopping on non-recoverable errors such as a malformed video.
[^xu1-cost]: Xu, A., *System Design Interview, Volume 1*, Ch. 14, PDF pp. 239–240. Supports the long-tail reasoning, CDN for popular videos only, and on-demand encoding for less popular content; the book states these as design suggestions, not measured results.
[^mdn-mse]: Mozilla Developer Network, "Media Source Extensions API," https://developer.mozilla.org/en-US/docs/Web/API/Media_Source_Extensions_API, read for this lesson. Supports script-controlled fetching, DASH moving logic to the client, and serving from a static file server or CDN.
[^xu1-stream]: Xu, A., *System Design Interview, Volume 1*, Ch. 14, PDF p. 227. Supports streaming as continuously receiving small amounts of data rather than copying a whole file first.
