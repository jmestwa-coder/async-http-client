# HTTP/2 stabilization — deferred items

A full-depth cold audit of the HTTP/2 work on this branch (5 parallel specialist reviews of the
committed `main...HEAD` diff, each finding adversarially re-verified) produced the fixes that landed
in this commit. This file records the findings that were **deliberately not shipped**, with the
reasoning — the place to look when deciding whether any of them is worth a follow-up.

Nothing here is a regression introduced by this branch; each is either pre-existing, out of scope for
HTTP/2 stabilization, an enhancement whose risk outweighs the stability it would add, or a finding
that adversarial verification refuted.

## Refuted by verification (not a bug)

- **Redundant (thundering-herd-loser) connection "lingers" on stream-open failure.** The audit
  claimed the open-failure branch in `NettyRequestSender.openHttp2Stream` never closes a
  redundant/draining parent. It does: that branch calls `abort(parentChannel, …)`, and
  `NettyRequestSender.abort` closes the channel when it is active. No leak. (If anything the opposite
  — closing the parent on a stream-open failure — is the intended #2160-style fail-fast recovery, and
  a stream that cannot open almost always means the parent is already compromised.)

## Pre-existing, narrow, left as-is

- **Stacked `Content-Encoding` (e.g. `gzip, deflate`).** `Http2ContentDecompressor` decodes a single
  coding and strips the whole `Content-Encoding` header. Multi-coding responses would be mis-decoded.
  Pre-existing (this branch only added the bomb guard around the existing logic); stacked codings are
  rare in practice. Fixing it (chain decoders in reverse order) is a separate enhancement.
- **`Connection`-listed field names not removed (RFC 9113 §8.2.2).** The named connection-specific
  fields (`Connection`, `Keep-Alive`, `Proxy-Connection`, `Transfer-Encoding`, `Upgrade`, and `TE`
  unless `trailers`) **are** stripped; what is not done is parsing a `Connection` header's *value* to
  drop the fields it enumerates. Netty's own encoder does not do this either, and servers tolerate
  stray tokens; low impact.
- **`OPTIONS *` sends `:path=/` not `:path=*`.** The URI model does not represent asterisk-form, so
  `Uri.toRelativeUrl()` coerces an empty path to `/`. Rare; pre-existing.

## Enhancements (risk/scope outweighs the stability gained now)

- **Blocking source reads on the event loop.** `Http2BodyWriter` reads each upload chunk
  (`InputStream.read` / file read) on the stream's event loop. This is the same model HTTP/1.1 uses
  (`ChunkedWriteHandler` reads on the loop), so it is **not a regression**; the only difference is
  blast radius (an H2 connection multiplexes siblings on that loop). Properly offloading blocking
  reads to an executor is a sizeable change with its own correctness surface. The class Javadoc states
  the one-chunk-at-a-time bound; consider offloading as a follow-up.
- **No reactive response backpressure (`AUTO_READ` not coupled to `onBodyPartReceived`).** A fast
  server can outrun a slow consumer. HTTP/1.1 behaves the same way, so this is not an H1↔H2
  divergence; it is a cross-cutting enhancement.
- **Dead-but-active pooled-connection health gate.** `Http2PingHandler` is `ALL_IDLE`-only and there
  is no health probe before reusing a pooled H2 connection. A connection the peer silently dropped can
  swallow one request before the failure is observed (then the standard close/abort path runs).
  Enhancement.
- **GOAWAY-queued requests are aborted, not retried.** Requests stranded by a GOAWAY are failed
  immediately (correct and safe — they were never written, so there is no double-send risk). Retrying
  them automatically would improve H1→H2 parity but is a behavioral change with its own risk.
- **`pendingOpeners` queue has no hard cap.** Under a server that grants few/no stream slots while the
  application keeps submitting, the queue can grow. This branch already drains and fails the queue on
  GOAWAY and on connection close, and rejects enqueue once draining/closing — so it no longer strands
  requests until the request timeout (#2160). A hard cap (fast-fail when full) is defense-in-depth.
- **Client-side Rapid Reset (CVE-2023-44487) RST limiter.** Netty enables the per-window RST limit only
  for servers. On the client a server RST flood is cheap to absorb (one stream-scoped failure per
  in-flight stream, no amplification, no way for a server to force the client to open streams), so
  there is no concrete vulnerability — `decoderEnforceMaxRstFramesPerWindow` on the client codec would
  be pure defense-in-depth.
- **Observability on the queue/orphan paths.** Additional debug/metrics around stream-slot acquisition,
  queueing, and orphan handling would aid diagnosis. Cosmetic.
