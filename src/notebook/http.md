---
title: "HTTP"
description: "HTTP carries requests and responses; the transport underneath is a separate choice."
---

HTTP is an application-layer protocol in which a client sends a request, with a method, target, headers, and optional body, and a server returns a response with a status code. Proxies can sit between them.[^rfc9110] [^mdn] Each exchange is independent: HTTP is stateless, so any state has to be carried in the request or kept by the application. HTTP does not define how bytes travel; it assumes a reliable transport connection. HTTP/1.1 and HTTP/2 commonly run over [TCP](/notebook/tcp/), usually with [TLS](/notebook/tls/); HTTP/1.1 connections are persistent by default and HTTP/2 multiplexes requests on one connection.[^rfc9112] HTTP/3 maps the same semantics onto QUIC, which runs over UDP.[^h3] A status code reports what the server decided, not whether a lost reply arrived, and a client should not automatically retry a non-idempotent method unless it knows the request is idempotent in practice, for example through a supported idempotency-key contract, or can detect that the original was never applied.[^rfc9110]

[^rfc9110]: R. Fielding, M. Nottingham, and J. Reschke (eds.), [RFC 9110, "HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), §3.3 (statelessness, reliable transport), §3.4 (messages), §9.2.2 (idempotent methods and retries), §15 (status codes).
[^rfc9112]: [RFC 9112, "HTTP/1.1"](https://www.rfc-editor.org/rfc/rfc9112.html), §9.3 (persistent connections); [RFC 9113, "HTTP/2"](https://www.rfc-editor.org/rfc/rfc9113.html), §5 (streams and multiplexing).
[^mdn]: MDN Web Docs, ["An overview of HTTP"](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Overview), "HTTP is stateless," persistent connections, and HTTP/2 multiplexing.
[^h3]: [RFC 9114, "HTTP/3"](https://www.rfc-editor.org/rfc/rfc9114.html), HTTP semantics over QUIC; [RFC 9000, "QUIC"](https://www.rfc-editor.org/rfc/rfc9000.html), §1: QUIC packets are carried in UDP datagrams. See also MDN Web Docs, ["HTTP/3"](https://developer.mozilla.org/en-US/docs/Glossary/HTTP_3).
