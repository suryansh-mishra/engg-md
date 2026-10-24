---
title: "Direct uploads, signed URLs, and multipart"
subtitle: "A signed URL lets a client write to storage without passing through your servers, but your servers must still decide what counts as an upload."
description: "Trace a direct-to-storage upload from signed URL to published file: what signing does and does not authorize, which checks the application must enforce itself, how multipart parts differ from a finished upload, and how to reconcile and clean up the failure cases."
readingTime: "7 min"
---

Sending every uploaded byte through an application server makes that server a slow pipe. A **direct upload** has the client send bytes straight to object storage instead. The application server keeps the decisions: who may upload, to which key, and when the file counts as real.

## What a signed URL grants

The backend signs one operation, such as "PUT this key until this time", using credentials it holds, and hands the resulting URL to the client. The SDK computes the signature itself; storage is not asked to sign anything. A presigned URL is a **bearer token**: anyone who holds it can perform that operation until it expires. It carries the permissions of the credential that signed it, and it stops working when that credential is revoked, deleted, or expires.[^s3-presigned] Treat the URL like a password with a deadline. S3 checks the expiry when each request arrives, the URL can be used many times until then, and an upload to an existing key replaces the object.[^s3-presigned]

Signing checks nothing about the bytes. A signed `Content-Type` binds the request only if that header is part of what was signed and the client must then send the same value;[^s3-upload] even then it is what the client declared, and declared types and extensions can be spoofed.[^owasp] A checksum proves the bytes match the checksum the client chose, not that they are valid media. The signature says "this caller may write here". It does not say "this is a valid JPEG".

## What the application must enforce

| Concern | Enforced by |
| --- | --- |
| Tenant and path | The server chooses the key, for example `tenant-id/uploads/random-id`, and signs only that key. The client never supplies a path. See [tenant boundaries](/system/learn/tenant-boundaries/). |
| Who may upload | Authorize the request for a signed URL as any other write. See [authentication and authorization](/system/learn/authentication-and-authorization/). |
| Integrity | Ask the client for a checksum and sign it into the request where the store supports that,[^s3-presigned] then compare it after upload. This catches transfer corruption, not bad content. |
| Size before upload | Limit what a client may start: per-user quota and rate limits, and a size bound in the grant. An S3 presigned POST policy can include a `content-length-range` condition that restricts file size.[^s3-post] |
| Size and type after upload | Check the stored size at finalization, then inspect the bytes. For images, decode and re-encode, and scan in a sandbox with resource limits.[^owasp] |
| Cleanup | Expire pending records and delete their objects, with the ordering rules below. |

A size check after upload is a safety check, not an abuse control: the bytes have already used bandwidth and storage by then. Quotas and pre-upload bounds handle abuse; content inspection handles safety. Do not rely on the extension or `Content-Type`.[^owasp]

## Multipart: parts are not the file

Large files are split into parts. In S3 multipart upload, the client **initiates** an upload and gets an upload ID, uploads numbered parts independently (in parallel, retrying only failed ones), then sends a **complete** request listing each part number with its ETag. Re-uploading a part number overwrites that part. The service assembles the object only at completion.[^mpu][^xu2-mpu]

Until then, the parts are stored and billed. The upload has no expiry, so it must be completed or aborted, and an abort does not stop part uploads already in flight. The documentation recommends a lifecycle rule that aborts incomplete uploads after a set time.[^mpu] The book adds that abandoned parts are garbage that a collection service must reclaim.[^xu2-gc]

A completed multipart upload is still not a published file. Storage now holds the object, but your database has not said it is ready to use. A Drive-style design makes this explicit: the metadata row starts as `pending` and flips to `uploaded` when the cloud store calls back on completion.[^xu1-drive] That callback, like a later `HEAD` request, only reports what storage held at that moment. It does not prove the bytes stay the same, and the client must never be the one to assert "ready".

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/upload-state-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/upload-state-timeline.svg" width="960" height="540" loading="lazy" alt="Sequence between client, application server, and object storage: request upload, receive signed URL while the row is pending, upload parts, complete, finalize moves the row to finalizing, the server reads and verifies one pinned object version, and the row moves to published pointing at that version. Below are three stopping points and what each leaves behind." />
  </a>
  <figcaption>Storage completion and application publication are separate steps. Publication points at the exact verified version, and each stopping point leaves something to clean up.</figcaption>
</figure>

## Verify, then freeze what you verified

A fresh key, a short expiry, and a re-check just before publishing are not enough. The signed URL is still valid until it expires, so a holder can overwrite the object after the check, even after the row says `published`. Verification must apply to bytes that can no longer change. Pick one of these:

- **Pin the version.** In a versioned bucket, every overwrite creates a new version with its own version ID.[^s3-versioning] Finalize reads one specific version, verifies it, and stores that version ID in the row. Later writes create versions the row never points to.
- **Copy to a key the client cannot write.** The server copies the verified version into a published location that no upload URL covers, and publishes that copy.
- **Make every write write-once.** A bucket policy can require conditional writes, so a write to an existing key fails.[^s3-cond] This must hold for all writers, including your own copy jobs, which then must send the condition too.

## Two systems, so reconcile

The object and the row live in different systems, so this is a dual write. Two failures follow: the writes can land in a different order, or one can fail while the other succeeds, leaving the systems inconsistent for good unless something reconciles them.[^ddia-dual] Make the row a small state machine, and change state with compare-and-set (`UPDATE … WHERE state = 'pending'`), so only one actor wins each transition:

1. `pending` to `finalizing`: the server starts verification. A sweeper may race it.
2. `finalizing` to `published`: only after the pinned or copied version passed the checks, recording that version.
3. `pending` to `expired`: the sweeper's move. After it, a late `finalize` finds `expired` and fails, so nothing is published after cancel.

Each stopping point then has an owner:

- **No finalize call arrives** (client closed the tab): the sweeper expires old `pending` rows and aborts any multipart upload. The row stays fenced: `expired` is terminal, and a late finalize never revives it. Cleanup is a separate job from that fence, because an expired row does not mean the storage is quiet. S3 checks expiry when a request arrives, so a transfer begun just before expiry can finish after it.[^s3-presigned] The documented example is a download; treat uploads the same way unless you bound them. Abort also does not stop part uploads already in flight.[^mpu] A one-shot delete can therefore be followed by a late completed object or leftover parts. Bound the in-flight time (the longest you allow one request to run, which must fit inside what your signing and client policy enforce), or repeat the reconciliation after that bound: list the staging prefix, and abort and delete whatever belongs to an `expired` row. A lifecycle rule is the backstop for both incomplete multipart uploads[^mpu] and completed staging objects,[^s3-lifecycle] but scope it to the staging prefix or tag. A generic expiry rule must never reach published objects or the pinned versions your rows point to.
- **Storage complete, finalize lost:** `finalize` should be safe to repeat. A retry moves the row forward from the same row state. See [idempotent consumers](/system/learn/idempotent-consumers/).
- **Finalizer stalls in `finalizing`:** give it a lease. The sweeper may reclaim it only after the lease ends, and the publish step must check it still owns the row.
- **Row published too early:** publish only after verification, so no name points at missing or unchecked bytes. The storage side has the same ordering rule, covered in [object storage](/system/learn/object-storage-data-and-metadata/).

<details class="knowledge-check">
<summary>A user uploads a file the server signed for `report.pdf`, but the bytes are an HTML page. The URL then leaks. What did signing protect, and what is still open?</summary>

Signing limited the writer to one key, and possibly one signed content type, until expiry. It did not inspect the bytes, so the HTML was accepted. Finalization must verify real content and size. Because the leaked URL can still overwrite the key until it expires, verification must be of one pinned version, or of a copy at a key the URL cannot write, or of a bucket where every write is write-once. A fresh key and a final `HEAD` do not close that window.

</details>

## Take it with you

A signed URL is a short-lived bearer permission for one operation. It authorizes where bytes may go, not what they are. Keep key choice, quotas, and content checks on the server, publish only the exact version you verified, change row state with compare-and-set, and give every half-finished state a cleanup path that survives requests already in flight.

## References

[^s3-presigned]: Amazon Web Services, "Download and upload objects with presigned URLs," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html, read for this lesson. Supports presigned URLs granting time-limited access using the credentials of the principal who created them, being usable multiple times until expiry, expiring at request-time checks (a download begun just before expiry continues past it) and no later than the signing credential, replacing an existing object with the same key, and checksum headers with Signature Version 4.
[^s3-upload]: Amazon Web Services, "Uploading objects with presigned URLs," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/PresignedUrlUploadObject.html, read for this lesson. Its example signs a content type and tells the uploader to send the same one. Whether a header is enforced depends on it being among the signed headers.
[^s3-post]: Amazon Web Services, "S3PostCondition," *AWS SDK for .NET* API reference, https://docs.aws.amazon.com/sdkfornet/v4/apidocs/items/S3/TS3PostCondition.html, read for this lesson. Its `ContentLengthRange` condition "restricts file size to the specified byte range." Presigned POST with a conditions list is shown in the Boto3 guide, https://boto3.amazonaws.com/v1/documentation/api/latest/guide/s3-presigned-urls.html, read for this lesson. The S3 POST policy reference page itself could not be retrieved.
[^s3-versioning]: Amazon Web Services, "Retaining multiple versions of objects with S3 Versioning," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/Versioning.html, read for this lesson. Supports every new object in a versioned bucket getting a unique version ID and an overwrite creating a new version.
[^s3-cond]: Amazon Web Services, "How to prevent object overwrites with conditional writes" and "Enforce conditional writes on Amazon S3 buckets," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html and https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes-enforce.html, read for this lesson. Supports `If-None-Match` failing a write when the key exists, its use with PutObject, CompleteMultipartUpload, and CopyObject, bucket policies that require it, and the note that copies into an enforced prefix must send the header.
[^owasp]: OWASP, "File Upload Cheat Sheet," https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html, first part read for this lesson. Supports `Content-Type` being spoofable, not trusting extensions alone, size limits, application-generated filenames, re-encoding images, and sandboxed scanning with resource limits.
[^s3-lifecycle]: Amazon Web Services, "Managing the lifecycle of objects" and "Lifecycle configuration elements," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/object-lifecycle-mgmt.html and https://docs.aws.amazon.com/AmazonS3/latest/userguide/intro-lifecycle-rules.html, read for this lesson. Supports expiration actions that delete objects, rule filters by key prefix, tag, or size, and expiry being carried out by S3 after eligibility, not at an exact moment. The bounded in-flight time, repeat reconciliation, and fencing design are this lesson's own reasoning.
[^mpu]: Amazon Web Services, "Uploading and copying objects using multipart upload in Amazon S3," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html, read for this lesson. Supports initiate, upload parts, complete; upload IDs; part overwrite; parts persisting and billed until completed or aborted; in-flight parts after abort; the lifecycle abort rule.
[^xu2-mpu]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide, Volume 2* (ByteByteGo imprint; Byte Code LLC, 2022), Ch. 9, "S3-like Object Storage," printed pp. 282–284 (PDF pp. 284–286; scanned book, read through OCR). Supports the upload ID, part ETags, the complete request, and reassembly.
[^xu2-gc]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 284–285 (PDF pp. 286–287). Supports orphan data such as half-uploaded or abandoned multipart uploads needing garbage collection.
[^xu1-drive]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 15, "Design Google Drive," PDF pp. 257–258 (the PDF has no printed page numbers). Supports the metadata status moving from pending to uploaded through an upload-completion callback. The same book's Ch. 14, PDF pp. 238–239, uses a pre-signed upload URL for video.
[^ddia-dual]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed., printed pp. 501–502 (PDF pp. 525–526). Supports dual writes failing through write-order races or partial failure and leaving systems inconsistent.
