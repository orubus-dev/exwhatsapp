# PROTOCOL.md — porting the multidevice protocol into exwa-core

The TS reference (Baileys) runs on Node. exwa runs the same protocol natively
in Rust, inside the app. This file maps what exists and what remains.

## Done (compiling, tested)

- **Frame codec** — 3-byte big-endian length prefix (`crypto::frame` / `unframe`).
- **Crypto primitives** — x25519, ed25519 identity, HKDF-SHA256, AES-256-GCM,
  AES-256-CBC + truncated HMAC-SHA256 transport frames with sequence counters.
- **Noise handshake shape** — `HandshakeMessage` protobuf (clientHello /
  serverHello / clientFinish), ephemeral generation, transcript mixing,
  DH-chain IKM, transport key derivation, encrypted clientFinish.
- **Account keys** — identity + noise static + signed prekey, serialized to
  SQLite (`store::save_identity`).
- **Binary node tree** — `Node { tag, attrs, content }` with IQ wrappers and
  the pairing-code stanza (`Node::pair_code_request`).
- **Session control flow** — connect to `wss://web.whatsapp.com/ws/chat`,
  handshake, encrypted receive loop, reconnect with backoff, event broadcast
  (`session::run`).

## TODO(PROTOCOL) — iterate against a live session

1. **clientHello payload details** — Baileys sends a protobuf
   `HandshakeMessage` whose clientHello carries the ephemeral key plus a
   `ClientPayload` (clientType = ANDROID, version tuple, user agent fields).
   Confirm the exact `ClientPayload` field set for an Android client and add
   it to `proto.rs`.
2. **serverHello validation** — decrypt the server payload (noise cert chain:
   `NoiseCertificate`, handshake static/public keys), verify signatures
   against the pinned WA root cert, then complete the DH chain exactly in the
   Baileys order: DH(e,e) → DH(e,s) → DH(s,e) → DH(s,s) — `noise.rs`
   `process_server_hello` already collects the four DHs; confirm the mix
   order against `wssNoise` and adjust the transcript hash steps.
3. **Binary node codec** — WA's XML-like layer uses a custom binary
   serialization (tags, string table, lists). Port `WABinary`'s
   `encodeBinaryNode`/`decodeBinaryNode` into `proto.rs` (byte-level spec is
   stable and public). Everything downstream (stanzas, messages) plugs into
   `Node`.
4. **Signal-style message crypto** — per-chat session ratchet (X3DH-ish
   prekey bundles from `/prekeys`, Double Ratchet chains) to encrypt
   `WebMessageInfo`. Baileys delegates to libsignal-js; exwa implements the
   same primitives with dalek crates (structure already in `crypto.rs`).
5. **Pairing code IQ** — `pair-code` stanza attrs confirmed live
   (`session::request_pairing` builds the stanza; the response returns the
   8-char code shown in the UI).
6. **Media pipeline** — `mediaConn` upload endpoint, multipart with
   `disable_recompress`, sidecar encryption (AES-CBC per media part) for
   status bypass + stickers with sound.
7. **Keepalive** — the edge expects periodic `<iq type="get"><ping/></iq>`
   and read receipts for the "no blue ticks" toggle to matter.

## Testing approach

- Unit tests cover every primitive (11/11 green).
- Protocol constants land behind `TODO(PROTOCOL)` and are verified with a
  paired test session before each release tag.

## One-to-one calling in 0.3.30

The default `native-calls` Cargo feature uses [whatsapp-rust 0.9.0](https://docs.rs/whatsapp-rust/0.9.0/whatsapp_rust/) and its direct-call host interface. Each host belongs to one live connection. It reuses that account's normal device, chat and session storage. It has no second login. Group calling and Opus-only media are outside this integration. EXWA’s existing WebRTC invitations are an explicit choice in the confirmation dialog. A failure in native mode never sends an invitation automatically.

The local authenticated engine handles `calls.capabilities`, `calls.incoming`, `calls.start`, `calls.accept`, `calls.reject`, `calls.end`, `calls.mute` and `calls.frame`. A new call uses one opaque local handle. No audio or video enters the general event stream. Frames are dropped on disconnect and do not enter a send queue. The optional development counters report aggregate frame counts only. The video sender checks retransmission and sink-drop counters every second. A sink drop requests an independent frame. Sustained pressure reduces the encoder bitrate before the next slow ramp up. An alert on its own does not prove that a call can be answered.

The native tests exchange real library offers in memory. They make no phone calls. Live testing requires an authorized recipient and confirmation of audible sound in each direction.
