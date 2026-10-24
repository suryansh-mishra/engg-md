---
title: "Media access control and DRM"
subtitle: "Each layer, from application checks to signed URLs to encryption and licenses, answers a different question, and none can prevent a viewer from recording what they can watch."
description: "Layer authorization, signed URLs, encrypted segments, and DRM licenses for protected media; learn what each layer enforces, where bearer URLs and stale entitlements leak access, and what DRM and watermarks cannot do."
readingTime: "8 min"
---

Protecting media is several separate checks stacked on one another. Mixing them up is the common error: a signed URL is not a license, and a license is not an authorization decision.

## Layer 1: application authorization

Before anything is signed, the application decides whether this user may play this title now, using the user's identity, tenant, and entitlement such as a subscription. Every later layer trusts that this decision happened, so it must run each time a URL or license is issued. See [authentication and authorization](/system/learn/authentication-and-authorization/) and [tenant boundaries](/system/learn/tenant-boundaries/).

## Layer 2: signed URLs at the CDN

The application hands the player a signed URL. In CloudFront, the application signs with a private key, and the distribution lists trusted key groups holding the matching public keys; the signature types are RSA 2048 and ECDSA 256.[^cf-signed][^cf-signers] These are CloudFront's own keys, not AWS IAM or STS session credentials, so a CloudFront URL's lifetime does not come from a role session. The policy is either a simple canned policy or a custom policy that can add a start time and an IP range.[^cf-signed] The edge checks the signature first and then does its normal cache lookup, so cached segments are served only to requests that pass.[^cf-signed] Query strings used by the application must be part of what is signed.[^cf-signed]

A signed URL is a bearer capability. Whoever holds it can use it, as often as they like, until its policy expiry. CloudFront checks the signature and expiry on every request, not once per viewer. After expiry, new requests fail, including range requests, though a transfer already in progress can finish.[^cf-signed] Nothing in that check calls your entitlement service. Until the policy expires or the trusted public key is removed, which invalidates every unexpired URL it signed (the key-rotation guidance warns against removing old keys early for this reason[^cf-signers]), the URL keeps working. That is a coarse switch, so plan for it as an emergency lever, not routine revocation.

Do not carry that model over to S3. An S3 presigned URL is signed with IAM credentials, expires no later than those credentials, and is a different mechanism with a different lifetime rule.[^s3-presigned] If your origin is S3, the CDN signature and the origin-access arrangement are two separate controls to design.

An IP restriction cuts down on sharing, but a viewer whose address changes mid-session, as on mobile networks, can be locked out. This is the lesson's reasoning.

Playback makes many requests: a manifest, variant playlists, initialization segments, and many media segments over minutes. A signed URL for the manifest does not automatically sign any of the others, so each asset needs its own protection. Options are signed URLs for every object, signed cookies that cover multiple restricted files such as all the files of an HLS video,[^cf-choose] or a custom policy scoped with a wildcard resource.[^cf-cookies] Decryption keys are a separate matter, handled by license authorization below. Very short expiry forces the player to refresh credentials, and long expiry widens the window in which a leaked one works. For a shared cache, the earlier warning still applies: a valid signature proves the request may fetch that path, not which bytes the path returns. See [image transforms and CDN caching](/system/learn/image-transforms-and-cdn-caching/).

## Layer 3: encryption and licenses

Signed URLs protect the file server. They do not protect copies of the files. The book offers three protections for owned video: DRM systems such as FairPlay, Widevine, and PlayReady, AES encryption with an authorization policy so only authorized users can decrypt on playback, and visual watermarking.[^xu1-drm] With encrypted segments, a leaked URL yields ciphertext, and access moves to whoever hands out keys.

In browsers, the Encrypted Media Extensions (EME) API is the common interface. The W3C Recommendation, published in 2017, says it does not define a content protection or DRM system. It defines how a page talks to one, and it leaves authentication and authorization to the page author, because license messages pass through the page.[^eme-rec] So the flow is: the player finds encrypted media, the page asks your license server for a license, your server authorizes the request again, and the client's Content Decryption Module (CDM) uses the key to decrypt.[^eme-rec] Only the Clear Key system is required to be implemented.[^eme-rec] The W3C now publishes a later Working Draft of EME that adds features, so check which revision you rely on.[^eme-wd]

A license can carry conditions. EME lets a key's status report that output restrictions are unmet. Content may be blocked or shown at lower quality, and a key whose license has expired is not usable.[^eme-rec] It also advises a separate key for each set of streams with a different policy, for example two resolutions, so each policy can be enforced independently.[^eme-rec]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/access-layers-and-limits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/access-layers-and-limits.svg" width="960" height="540" loading="lazy" alt="Four steps left to right: application authorization, signed URLs or cookies at the CDN for every asset, key and license, and output. Under each is a box saying what it does not stop. A bottom box gives a hypothetical stale-access window." />
  </a>
  <figcaption>Each layer gates something different, and each leaves something open. The last step, what a viewer sees and hears, is outside every key.</figcaption>
</figure>

## What DRM cannot do

DRM limits who gets a key and under what playback conditions. It cannot make recording impossible. A device that displays video and plays audio for a legitimate viewer can be recorded by a camera or capture device aimed at it, and no license check sees that. This is reasoning from how playback works, not a claim from the sources, which do not promise otherwise. Whatever bytes and keys a client has already received cannot be recalled either; a later license check can only refuse new ones. EME's supported content is encrypted under container-specific "common encryption" schemes that leave the container structure unencrypted, so metadata stays visible to the application.[^eme-rec] That describes EME's supported content, not every DRM or encryption format.

Watermarks answer a different question. The book describes a watermark as an overlay with identifying information, such as a logo or company name.[^xu1-drm] That marks ownership. Marking each viewer's stream to trace a leak is a separate technique, which needs per-viewer variants and so cuts into cache sharing.

## Stale access is a window, not a switch

The edge verifies the signature and expiry on every request, but it does not ask your entitlement service anything, so access ends only when the credential's policy expires, a trusted key is removed, or you have built a revocation check yourself. With hypothetical numbers, a subscription ends at 10:00, a signed URL issued at 9:58 with a five-minute policy expiry still works until 10:03, and a license issued at 9:00 for 24 hours can keep decrypting what the player already has until it expires. Shorter lifetimes shrink the window but add refresh traffic and more dependence on the authorization and license services. Keep tenant and entitlement checks at issuance, and treat expiry, with key removal as a coarse emergency lever, as the revocation mechanism.

<details class="knowledge-check">
<summary>A player gets a signed CloudFront URL for an HLS master playlist. The variant playlists, segments, and key file sit at unsigned paths on the same distribution. What does the signature protect, and how would you fix it?</summary>

It protects only the request for the master playlist. Signing one URL does not sign the variant playlists, segments, or key. If those paths are reachable without a signature, anyone who learns them can fetch them. Protect every asset: per-object signed URLs, or signed cookies for the whole set of files. Encrypt the segments and hand out the key only through a license or key endpoint that checks authorization on its own. Even then, a leaked credential works until its policy expires, and bytes already delivered cannot be recalled.

</details>

## Take it with you

Authorize at the application, sign every asset the CDN may serve (a signed manifest does not cover the rest), encrypt what the CDN serves, and make license issuance a second authorization point. Each layer has an expiry window and an open end. Use short lifetimes to bound stale access, and do not describe DRM as preventing capture.

## References

[^cf-signed]: Amazon Web Services, "Use signed URLs," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-signed-urls.html, read for this lesson. Supports trusted key groups with public keys, RSA 2048 and ECDSA 256 signatures, canned and custom policies with start time and IP range, signature validation followed by normal cache lookup, expiry checked at request time (a download in progress can finish; later range requests and restarts fail), and query strings needing to be signed.
[^cf-signers]: Amazon Web Services, "Specify signers that can create signed URLs and signed cookies," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-trusted-signers.html, read for this lesson. Supports trusted key groups being recommended, RSA 2048 or ECDSA 256 key pairs, and the rotation procedure that keeps old public keys until URLs signed with them have expired so as not to invalidate them.
[^cf-choose]: Amazon Web Services, "Decide to use signed URLs or signed cookies," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-choosing-signed-urls-cookies.html, read for this lesson. Supports signed URLs for individual files and signed cookies for multiple restricted files such as all the files of an HLS video.
[^cf-cookies]: Amazon Web Services, "Use signed cookies," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-signed-cookies.html, read for this lesson. Supports signed cookies covering multiple files, and a custom policy reused for multiple files by using wildcard characters in the resource.
[^s3-presigned]: Amazon Web Services, "Download and upload objects with presigned URLs," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html, read for this lesson. Supports S3 presigned URLs using the signing principal's credentials and expiring no later than temporary credentials such as IAM role sessions.
[^xu1-drm]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 14, "Design YouTube," PDF p. 239 (the PDF has no printed page numbers). Supports DRM systems (FairPlay, Widevine, PlayReady), AES encryption with an authorization policy, and visual watermarking as logo or name overlays.
[^eme-rec]: W3C, "Encrypted Media Extensions," W3C Recommendation, 18 September 2017, https://www.w3.org/TR/2017/REC-encrypted-media-20170918/, read for this lesson. Supports the specification not defining a DRM system, leaving authentication and authorization to page authors with messaging mediated by the page, only Clear Key being required, the CDM as the client component that decrypts, key status values for output restrictions, a key being unusable after license expiry or unmet output conditions, the advice to use distinct keys per policy group, and supported content having common encryption with an unencrypted container.
[^eme-wd]: W3C, "Encrypted Media Extensions," Working Draft (13 October 2026), https://www.w3.org/TR/encrypted-media/, read for this lesson (a draft of a later revision, not a Recommendation). It says it adds features since the 2017 Recommendation, including an `encryptionScheme` attribute and querying the status of a key tied to an HDCP policy.
