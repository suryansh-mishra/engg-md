---
title: "Encoding, versioning, and compatibility"
subtitle: "Why old and new code must read each other's messages."
description: "Explain backward and forward compatibility in rolling upgrades, how field numbers and names shape wire formats such as Protocol Buffers and JSON, and why a version label does not guarantee safe evolution."
readingTime: "7 min"
---

You add a `priority` field to the reservation API and deploy the new server. Some clients have not updated yet. A moment later, a new client talks to a server that has not been upgraded. Both situations are normal, and the API has to survive them.

## Old and new code coexist

In a rolling upgrade, servers are replaced a few at a time, and clients update on their own schedule, so old and new versions run together. That means data formats must work across versions, not only within one.[^ddia-modes]

Two terms describe the directions. Backward compatibility means newer code can read data written by older code. Forward compatibility means older code can read data written by newer code.[^ddia-modes] For a request-response API, an old client calling a new server needs backward compatibility on the request and forward compatibility on the response. The reverse pairing flips both.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/rollout-compatibility.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/rollout-compatibility.svg" width="960" height="540" loading="lazy" alt="Two by two grid of old and new clients against old and new servers, showing which pairings need backward compatibility and which need forward compatibility for requests and responses." />
  </a>
  <figcaption>Each mixed pairing needs both directions: one for the request and one for the response.</figcaption>
</figure>

## How the format identifies fields

How a field is identified on the wire decides which changes are safe.

- **JSON** carries field names as text. Renaming `member_id` to `user_id` breaks every reader that expects the old name.
- **Protocol Buffers** identifies fields by number. Names can change without affecting the bytes, but the numbers are the contract.[^ddia-proto]

The Protocol Buffers guide lists what is wire-safe: adding fields, removing fields (reserving the number so it cannot be reused), and adding enum values. Changing a field number is not safe, and reusing a removed number makes decoding ambiguous.[^proto3] Old code ignores tags it does not know, and proto3 preserves those unknown fields when it re-serializes a message.[^proto3]

Preserving unknown fields matters for read-modify-write. If an old service decodes a record, updates one field, and writes it back, it can silently drop fields it did not know about, which is the data loss DDIA illustrates.[^ddia-modes] A format or client library that discards unknowns turns a harmless extra field into lost data.

Some changes are wire-compatible yet still unsafe:

- Widening `int32` to `int64` works until a new value exceeds what an old reader can hold, and it can be truncated.[^ddia-proto]
- Adding an enum value is wire-safe, but old application code with an exhaustive `switch` can fail on the new value.[^proto3]
- ProtoJSON uses field names, so renaming a field can break JSON clients even when binary clients are fine.[^proto3]

A decoder cannot detect a change in meaning. If `duration` changes from minutes to seconds under the same field number or name, old and new code parse each other's messages without error and compute wrong answers.

## Versioning is a policy, not a fix

Interfaces can break at the URL or parameter level (renaming a route, making an optional parameter mandatory) or in the message schema (changing a field's type). Vitillo recommends preferring backward-compatible changes, catching breaking ones with interface-definition diff tools in CI, and, when a break is unavoidable, using an explicit versioning scheme such as a URL prefix, a header, or content negotiation.[^vitillo-evolution]

A version label does not migrate anyone. `/v2/` only gives callers somewhere to move to; you still have to support `/v1/` for as long as clients use it, and the semantics need to match what the label promises.

A safer sequence for adding a field:

1. Deploy readers that accept the field as optional with a default.
2. Start writers that send it.
3. Keep behavior unchanged for callers who omit it.
4. Only later, if ever, make it required in a new version.

The same applies to [pagination tokens](/system/learn/resources-and-pagination/) and [error types](/system/learn/errors-and-retry-contracts/): they are part of the wire contract, so clients must ignore values they do not recognize.

<details class="knowledge-check">
<summary>A team removes the Protocol Buffers field <code>priority = 4</code> and, a month later, adds <code>region = 4</code> using the same number. All services were redeployed. Why is this still dangerous?</summary>

Old clients, stored messages, or queued data may still contain field 4 as `priority`. A reader that now treats field 4 as `region` decodes it with the wrong meaning. Removed field numbers should be reserved and never reused.

</details>

## Takeaway

Assume old and new code will meet. Change formats additively, never reuse or reinterpret a field, preserve or ignore unknown fields, and treat a version label as a promise about behavior, not a migration.

## References

[^ddia-modes]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied second edition, ch. 5 "Encoding and Evolution," introduction and "Modes of Dataflow," printed pp. 161-162; supplied PDF pp. 185-186. Supports rolling upgrades with mixed versions, the definitions of backward and forward compatibility, the request/response directions for APIs, and unknown-field loss on read-modify-write.
[^ddia-proto]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied second edition, ch. 5, "Protocol Buffers / Field tags and schema evolution," printed pp. 170-171; supplied PDF pp. 194-195. Supports field tags rather than names identifying fields, tag reuse being unsafe, and int32 to int64 truncation. This concerns the binary representation, not JSON mappings or application rules.
[^proto3]: Protocol Buffers documentation, ["Language Guide (proto3)," "Updating A Message Type"](https://protobuf.dev/programming-guides/proto3/#updating). Supports wire-safe and wire-unsafe changes, reserving removed numbers, unknown field preservation, exhaustive enum switch risk, and ProtoJSON name sensitivity.
[^vitillo-evolution]: Roberto Vitillo, Understanding Distributed Systems, ch. 5 "APIs," "Evolution," printed pp. 49-50; supplied PDF pp. 51-52. Supports breaking changes at endpoint and message level, versioning mechanisms, preferring compatible evolution, and checking interface differences in CI.
