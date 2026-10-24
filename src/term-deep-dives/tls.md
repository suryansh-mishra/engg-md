---
title: "TLS"
description: "The checks TLS makes before it encrypts, shown by letting an impostor through one of them on purpose."
readingTime: "9 min"
---

The definition separates TLS from authorization. A finer split is hidden inside TLS itself: encrypting a connection and knowing *who* is at the other end are different checks, and a client can have the first without the second. This page runs both, plus the early-data case where the protocol's own rules leave a replay hole open.

## How it works: key agreement, then a claim about a name

A handshake does two jobs. The two sides agree on fresh keys, and the server proves it is the party named by a certificate. The server sends its certificate chain and a signature made with the certified private key over the handshake so far. In TLS 1.3 that signature is the `CertificateVerify` message.[^deep-tls-verify] This describes a full, certificate-authenticated handshake. A resumed PSK handshake bootstraps from keys of an earlier connection instead of a full handshake and need not repeat the certificate exchange.[^deep-tls-psk] Key agreement alone gives you a private channel to *someone*. The client's checks decide whether that someone is the one it meant to reach.

On receiving the certificate the client does three separate things. It builds a chain from the certificate to a root it already trusts and checks validity and signatures. It checks that the certificate is valid for the name it intended to connect to, which for a web service means matching the name against the certificate's subject alternative names.[^deep-tls-name] And it checks the signature to confirm the sender holds the key. Skip the first two and every other property stays: the bytes are encrypted, but to whoever answered.

<figure class="lesson-figure">
  <a href="/images/terms/tls.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/tls.svg" width="960" height="440" loading="lazy" alt="A client that trusts certain roots and expects pay.demo.test sends a ClientHello; the server replies with its certificate chain, a CertificateVerify signature and Finished. The client runs three checks in order: the chain leads to a trusted root, the certificate covers the expected name, and the signature proves possession of the key. Any failure aborts before ordinary application data; if all pass, application data travels in authenticated encrypted records. This is a full certificate-authenticated handshake; a resumed PSK handshake need not repeat it, and 0-RTT early data is sent earlier." /></a>
  <figcaption>In this full certificate-authenticated handshake, the client's three checks come before the first ordinary application byte; resumed PSK handshakes need not repeat them, and 0-RTT early data (see the failure case) is the exception that is sent earlier. If it skips the first two, the channel is still encrypted but its peer is unnamed.</figcaption>
</figure>

After the handshake, TLS 1.3 protects each record with an AEAD cipher, which hides the content and detects modification in one operation.[^deep-tls-record] QUIC takes the same handshake messages but does not use this record layer: it carries them in CRYPTO frames and protects QUIC packets itself.[^deep-tls-quic]

## Read the code: five connections, one flipped bit

[tls.py](/examples/terms/tls.py) runs real TLS from Python's `ssl` module and OpenSSL, but the two ends exchange bytes through in-memory buffers, so there is no socket or port. It uses the `openssl` command to create a throwaway root, a legitimate server certificate for `pay.demo.test`, and an impostor certificate with the same name from an issuer the client does not trust. Note the two client configurations:

```python
def verifying_client_ctx():
    ctx = ssl.create_default_context(cafile=path("demo-root.crt"))
    return ctx


def unverified_client_ctx():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx
```

Run `python3 tls.py`. It needs Python 3.10+ and the `openssl` command, creates `./.tls-deep-dive-pki`, and removes it at the end (it refuses to start if the folder already exists). On macOS (Darwin arm64, Python 3.14.5, OpenSSL 3.6.2) it printed the following and exited 0. The wording of line 5's reason string comes from OpenSSL and can differ between versions.

```text
1. TLSv1.3 verified peer CN=pay.demo.test; record header 170303 len 48; plaintext visible on wire: False; server read: True
2. impostor with the right name, untrusted issuer: SSLCertVerificationError: unable to get local issuer certificate
3. trusted certificate, wrong expected name: SSLCertVerificationError: Hostname mismatch, certificate is not valid for 'billing.demo.test'.
4. non-verifying client + impostor: TLSv1.3 handshake ok; wire is ciphertext: True; the impostor read the plaintext: True
5. one flipped bit in a record: server raised SSLError (RECORD_LAYER_FAILURE); nothing was delivered
OK
```

| Run | Encrypted on the wire | Peer matches expected name | Result |
| --- | --- | --- | --- |
| 1 verifying, real server | yes | yes | data delivered |
| 2 verifying, impostor with the right name | would be | chain not trusted | handshake refused |
| 3 verifying, real server, wrong expected name | would be | name mismatch | handshake refused |
| 4 non-verifying, impostor | yes | not checked | **impostor reads plaintext** |
| 5 verifying, one flipped bit | yes | yes | record rejected |

Line 1 shows the record header `17 03 03`, an application-data record, and a length of 48 bytes for a 26-byte message: the extra 22 are the 5-byte header, a 1-byte inner content type and a 16-byte tag, which is consistent with TLS 1.3 record framing. Line 4 is the lesson. The handshake succeeded, the wire was ciphertext, and the impostor still read the secret, because the client had switched off the checks that would have refused it. Lines 2 and 3 are the other direction: two *different* checks each stopped a connection although the traffic would have been encrypted. Line 5 is the integrity half: a single flipped bit was an error, never altered plaintext.

## Failure case: early data and the interleaving the client did not intend

TLS 1.3 lets a client resume a session and send application data in its first flight, 0-RTT. That data has weaker properties: it is not forward secret, and TLS gives it no replay protection between connections.[^deep-tls-0rtt] Duplicating a request is one threat. The specification also lists reordering, where an attacker who stored a message releases it *later* than the client intended, such as moving a delete to after a create.[^deep-tls-replay] So a client may send only early data it deems safe to replay, and a server needs to guard against both duplicates and the number of replays. An origin behind an intermediary can answer `425 Too Early` to a request marked `Early-Data` and make the client retry after the handshake.[^deep-tls-425] "Idempotent" is not enough, since a replayed idempotent request can still arrive in a different order relative to other requests. QUIC's 0-RTT has the same exposure; QUIC's own state handling tolerates replay, but the application protocol it carries does not.[^deep-tls-quic-replay]

A common slip nearby: concluding that a verified server means the *user* is allowed. Run 1 only established which server key you reached. Permissions are checked elsewhere, as in [authentication and authorization](/system/learn/authentication-and-authorization/).

## Related mechanisms

[TLS handshakes, certificates and trust](/networking/tls-handshakes-certificates-and-trust/) follows chain building, trust stores and the reason a mismatch fails. The [tls_trust_demo.py](/examples/networking/tls_trust_demo.py) experiment covers a related matrix. [HTTP](/notebook/http/) is typically what runs inside the protected channel, and [UDP, QUIC and stream multiplexing](/networking/udp-quic-and-stream-multiplexing/) shows how QUIC uses these handshake messages without TLS records.

<details class="knowledge-check">
<summary>A client connects with certificate verification turned off "for testing," and the handshake succeeds with TLS 1.3. Which of the three properties (confidentiality, integrity, named-peer authentication) does it still have, and which has it lost?</summary>

It still has encryption between its own end and whoever answered. That deters a purely passive observer and detects an unkeyed bit flip (run 5's corruption is rejected), but it has lost named-peer authentication, so it has no confidentiality or integrity guarantee *to the intended server* against an active attacker on the wire. An on-path attacker can terminate one TLS session with the client and open a second one to the real server, then read, alter and re-encrypt everything in between. Run 4 shows the reading half with an impostor that simply answered. Encryption and authentication are separate checks, and turning off the second removes the guarantee the first was meant to support.

</details>

## Takeaway

In a full certificate-authenticated handshake, TLS proves that the party you handshook with holds a key certified for the name you expected, then protects the records. Keep verification on, and keep authorization separate. Treat 0-RTT data as replayable and reorderable, and send only requests that survive that.

## References

[^deep-tls-verify]: IETF, [RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-4.4.3), §4.4.3 "Certificate Verify": a signature over the handshake transcript proves possession of the private key matching the certificate; §4.4.2.4 "Receiving a Certificate Message" covers the client's validation of the chain.
[^deep-tls-name]: IETF, [RFC 9525](https://www.rfc-editor.org/rfc/rfc9525#section-6), §6 "Verifying Service Identity": the client compares the identifiers it meant to reach against the identifiers presented in the certificate, using subject alternative names; matching rules are in that section.
[^deep-tls-psk]: IETF, [RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-2.2), §2.2 "Resumption and Pre-Shared Key (PSK)": the key from an earlier handshake bootstraps the cryptographic state "instead of a full handshake"; §4.4 says Certificate and CertificateVerify are "only sent under certain circumstances," and §4.4.3 ties CertificateVerify to authenticating via a certificate.
[^deep-tls-record]: IETF, [RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-5.2), §5.2 "Record Payload Protection": TLS 1.3 records are protected with AEAD, with a content type carried inside the encrypted structure. The 48-byte total in the program's line 1 is arithmetic from that framing and was observed, not assumed.
[^deep-tls-quic]: IETF, [RFC 9001](https://www.rfc-editor.org/rfc/rfc9001#section-3), §3 "Protocol Overview" and §4.1: handshake messages are carried directly in QUIC CRYPTO frames; "TLS record protection is not used by QUIC."
[^deep-tls-0rtt]: IETF, [RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-2.3), §2.3 "0-RTT Data": early data is not forward secret and has no guarantee of non-replay between connections.
[^deep-tls-replay]: IETF, [RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-8), §8 "0-RTT and Anti-Replay" (clients MUST only send early data they deem safe to replay; servers SHOULD guarantee at-most-once acceptance by some mechanism) and Appendix E.5 "Replay Attacks on 0-RTT," which lists duplicated side effects and reordering such as "moving a delete to after a create." The word "interleaving" in this note is its own reading of the reordering item.
[^deep-tls-425]: IETF, [RFC 8470](https://www.rfc-editor.org/rfc/rfc8470), §5.1 (`Early-Data` request header) and §5.2 ("425 Too Early"); clients that use early data MUST retry requests that receive a 425.
[^deep-tls-quic-replay]: IETF, [RFC 9001](https://www.rfc-editor.org/rfc/rfc9001#section-9.2), §9.2 "Replay Attacks with 0-RTT": QUIC is not vulnerable to replay "except via the application protocol information it might carry."
