---
title: "TLS handshakes, certificates, and trust"
subtitle: "TLS proves which key you reached and protects the bytes; whether that peer should be allowed to do anything is a separate decision."
description: "Walk through the TLS 1.3 handshake, what certificate and hostname validation actually establish, how mutual TLS differs from authorization, why TLS 1.3 records use AEAD, and the 0-RTT replay caveat, with a loopback demo."
readingTime: "10 min"
---

TLS promises three things on top of a TCP stream: the bytes are confidential, they cannot be altered undetected, and you are talking to the holder of a particular key. Everything else people assume ("it is the right company," "it may call this API") is a policy decision TLS does not make. This lesson covers TLS 1.3, which is what current clients negotiate where both ends support it.

## The handshake in one round trip

The client sends a **ClientHello** with its key-exchange share and usually the server name it wants. That name travels in the `server_name` (SNI) extension, typically a DNS host name, and may be absent, for example when the client dials an IP address.[^rfc6066] The figure shows the common one-way case: certificate authentication of the server only. A pre-shared-key handshake omits the Certificate and CertificateVerify messages, and mutual TLS adds client ones. The server answers with a **ServerHello** carrying its share; from there both ends can derive keys, so every later handshake message, including the server's certificate, is encrypted.[^rfc8446-diff] The server then sends its **Certificate** chain, a **CertificateVerify** (a signature that proves it holds the certificate's private key), and **Finished**, a check over the whole handshake. The client sends its own Finished and application data can flow after one round trip.[^rfc8446-overview] QUIC uses the same handshake messages and key schedule, but carries them in its own packets and protects those with QUIC's packet protection, so it integrates TLS's handshake and keys rather than using the TLS record layer.[^rfc9001-tls]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of a TLS 1.3 handshake with a panel of client checks">
  <a href="/images/notebooks/networking/tls13-handshake-checks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the TLS 1.3 handshake diagram at full size">
    <img src="/images/notebooks/networking/tls13-handshake-checks.svg" width="900" height="470" loading="lazy" alt="In the one-way, server-authenticated case, client and server exchange ClientHello, ServerHello, encrypted EncryptedExtensions, Certificate, CertificateVerify and Finished, then the client's Finished, then application data protected by authenticated encryption. A panel lists five client checks: trusted chain, validity period, name match, CertificateVerify, Finished. A second panel warns that 0-RTT early data can be replayed." />
  </a>
  <figcaption>Figure 1. The TLS 1.3 handshake, and what a client verifies before it trusts the channel.</figcaption>
</figure>

TLS 1.3 changed the record layer. All ciphers are modeled as **authenticated encryption with associated data (AEAD)**, one operation that encrypts and authenticates each record.[^rfc8446-aead] The book's TLS section, written for earlier versions, describes a separate HMAC authenticator for each record; in TLS 1.3 that is no longer a separate step on the record. HMAC still appears, inside the key derivation (HKDF) and the Finished message, which is why you may see both described.[^book-tls][^rfc8446-diff] Do not carry the TLS 1.2 mental model into TLS 1.3 debugging.

## What certificate validation establishes

A certificate binds a name to a public key and is signed by an issuer. The client builds a chain from the server's certificate to a root it already trusts and checks signatures and validity periods; RFC 5280 defines the path validation procedure, which TLS leaves out of scope.[^rfc5280][^rfc8446-cert] The book explains the same idea as certification authorities vouching for public-key bindings.[^book-cert]

Chain validity alone is not enough: **the name must match.** A client constructs the reference identifiers it expects from the host it dialed and compares them against the identifiers in the certificate; RFC 9525 specifies this, and it explicitly separates identity matching from other checks such as expiry and revocation.[^rfc9525] A valid certificate for another host is still the wrong server. Libraries that make hostname checking optional, or code that disables verification to "get past" a test failure, give up the assurance that the peer is the *named* one: an active attacker with any certificate can then impersonate it. Passive confidentiality still exists, and other mechanisms can supply identity (key pinning, or a PSK identity), but a name-verifying client should not drop the check.

Note what the trust decision depends on: the **trust store** of the client. A private CA works only where its root is installed. Failure to build a chain, expiry, a name mismatch and an unknown issuer all surface as different errors, and reading the specific message is the quickest diagnosis.

## Mutual TLS is authentication, not authorization

TLS 1.3 always authenticates the server and only optionally authenticates the client; authentication uses either a certificate or a symmetric pre-shared key (PSK).[^rfc8446-auth] In **mutual TLS (mTLS)** the server also requests a client certificate. RFC 8446 lets a server at its discretion proceed without client authentication or abort with a `certificate_required` alert when a client sends none.[^rfc8446-recv] Passing mTLS proves the client holds a key certified by an issuer the server trusts. It does *not* say what that client may do. The server still needs an authorization rule, such as "the certificate named `reports-batch` may call this endpoint". Otherwise any certificate from the same CA reaches everything.

Another TLS 1.3 detail catches people: the client finishes its handshake before the server has verified the client certificate, so a rejected client can see a *successful* connect and then fail on its first read.

## 0-RTT early data

TLS 1.3 can send application data in the first flight when the client has a pre-shared key from an earlier session, saving a round trip. The cost: "TLS does not provide inherent replay protections for 0-RTT data." A network attacker can duplicate that flight, and in multi-zone deployments can cause a request to run in more than one place.[^rfc8446-0rtt] "Idempotent method" is not a strong enough test: with other clients writing in between, a replayed older `PUT` can overwrite a newer value. The safe default is to send only read-only or no-action requests as early data. Servers should provide replay protection where they accept early data, but clients cannot tell if they do.

## What I ran

`tls_trust_demo.py` creates a throwaway CA and certificates with the `openssl` command in a temporary directory it deletes, serves TLS 1.3 on `127.0.0.1`, and attempts six connections. On macOS with Python 3.14 and OpenSSL 3.6.2 (2026-10-23):

```text
1 trusted CA, right name: handshake ok, TLSv1.3, TLS_AES_256_GCM_SHA384
2 trusted CA, wrong name: SSLCertVerificationError: Hostname mismatch, certificate is not valid for 'other.demo.test'.
3 default trust store    : SSLCertVerificationError: unable to get local issuer certificate
4 mTLS, no client cert  : handshake ok, TLSv1.3, TLS_AES_256_GCM_SHA384
4 mTLS, no client cert  : SSLError ... TLSV13_ALERT_CERTIFICATE_REQUIRED
5 mTLS, valid client cert: first read -> b'ok'
6 mTLS, valid cert, not allowed: first read -> b'forbidden'
```

Attempts 2 and 3 fail before any application byte; attempt 4 shows the late failure described above; attempt 6 has a perfectly valid certificate and is still refused by the server's own policy check. [Download tls_trust_demo.py](/examples/networking/tls_trust_demo.py). The TLS handshake itself is done by the standard library; the script does not implement any cryptography.

## Failure trace

| Error or symptom | Meaning | Look at |
| --- | --- | --- |
| Hostname mismatch | Certificate is valid but not for the name dialed | The name in the URL; the certificate's SAN list |
| Unable to get local issuer certificate | Chain does not reach a trusted root | Trust store; missing intermediate on the server |
| Certificate expired | Outside the validity period | Renewal automation; clock skew |
| Connect succeeds, first read fails with alert | Server rejected the client certificate (TLS 1.3) | Client cert, CA, `certificate_required` |
| 403 after a good handshake | Authenticated but not authorized | Server authorization rules |
| Duplicated request after a reconnect | Replayed early data or a retried request | 0-RTT use; idempotency |

<details class="knowledge-check">
<summary>A service accepts any client whose certificate was issued by the company's internal CA. Is it secured by mTLS?</summary>

It is authenticated, but not authorized. Every holder of an internal certificate, including unrelated services, can connect. The server must also check *which* identity (subject or SAN) is allowed for each operation.

</details>

**Takeaway:** TLS 1.3 gives a confidential, tamper-evident channel to the holder of a key. The client must check the chain and the name; the server must still decide what an authenticated peer may do, and early data must be safe to replay, which is stricter than idempotent.

## References

[^rfc8446-diff]: [RFC 8446, The Transport Layer Security (TLS) Protocol Version 1.3](https://www.rfc-editor.org/rfc/rfc8446), §1.2 Major Differences from TLS 1.2 (AEAD only; handshake messages after ServerHello encrypted; HKDF; 0-RTT mode).
[^rfc8446-overview]: RFC 8446, §2 Protocol Overview, with §4.4.3 CertificateVerify and §4.4.4 Finished.
[^rfc8446-aead]: RFC 8446, §5.2 Record Payload Protection.
[^book-tls]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§8.5.3 Transport Layer Security (TLS, SSL, HTTPS)](https://book.systemsapproach.org/security/systems.html), "Handshake Protocol" and "Record Protocol", read 2026-10-23. Project reports CC BY 4.0.
[^rfc5280]: [RFC 5280, Internet X.509 PKI Certificate and CRL Profile](https://www.rfc-editor.org/rfc/rfc5280), §6 Certification Path Validation.
[^rfc8446-cert]: RFC 8446, §4.4.2.4 Receiving a Certificate Message (detailed certificate validation is out of scope for TLS; see RFC 5280).
[^book-cert]: Book (Version 6.2-dev), [§8.3.1 Predistribution of Public Keys](https://book.systemsapproach.org/security/key-distro.html#predistribution-of-public-keys), certificates and certification authorities.
[^rfc9525]: [RFC 9525, Service Identity in TLS](https://www.rfc-editor.org/rfc/rfc9525), §6 Verifying Service Identity (reference identifiers; expiry and revocation checks are out of scope) and §6.3 Matching the DNS Domain Name Portion.
[^rfc6066]: [RFC 6066, TLS Extensions: Extension Definitions](https://www.rfc-editor.org/rfc/rfc6066), §3 Server Name Indication (host names; the extension is optional).
[^rfc9001-tls]: [RFC 9001, Using TLS to Secure QUIC](https://www.rfc-editor.org/rfc/rfc9001), §3 Protocol Overview and §4 Carrying TLS Messages (handshake messages travel in QUIC CRYPTO frames; "TLS record protection is not used by QUIC").
[^rfc8446-auth]: IETF, [RFC 8446, §1 Introduction](https://www.rfc-editor.org/rfc/rfc8446#section-1), authentication by asymmetric certificates or a symmetric pre-shared key; server always authenticated, client optionally.
[^rfc8446-recv]: RFC 8446, §4.4.2.4 (an empty client Certificate: the server may continue without client authentication or abort with "certificate_required").
[^rfc8446-0rtt]: RFC 8446, §2.3 0-RTT Data and §8 0-RTT and Anti-Replay.
