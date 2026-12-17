# Security Policy

exwa handles a live WhatsApp session. Treat security reports with the same
seriousness you would give a messaging client.

## Supported versions

| version | supported |
|---------|-----------|
| 0.2.x   | yes (latest release only) |
| 0.1.x   | best effort |

## What is in scope

- The Rust engine (`core/`): Noise handshake, certificate pinning, crypto
  primitives, protocol framing, the pairing flow.
- The local API surface (`api.rs`, the loopback WebSocket): any way to reach
  it from outside the app process.
- The OTA path (`ota/latest.json`, `OtaManager`): manifest spoofing, sha256
  bypass, install-flow abuse.
- Privacy pipeline guarantees (anti-delete, view-once, receipts).
- Anything that makes session data leave the device.

## Out of scope

- Attacks that require root on the user's device or physical access before
  the first unlock.
- The `site/` static pages (report via a normal GitHub issue).
- The WhatsApp service itself — report those to Meta.

## How to report

Email: **orubusdev@gmail.com** (the maintainers' direct inbox — this is the channel for everything security-related)

Include: affected version, device/OS, a minimal reproduction, and logs if
relevant (`adb logcat -s exwa-core`). You will get an acknowledgement within
72 hours and a status update every 7 days until resolution. We credit
reporters in the release notes by default — say so if you prefer otherwise.

## Design notes for reviewers

- The engine speaks only to `web.whatsapp.com` over WSS (TLS via rustls with
  bundled roots) and verifies the server Noise certificate chain against a
  pinned root public key before trusting transport frames.
- The only local listener is a WebSocket bound to `127.0.0.1` inside the app
  process. The Android network security config blocks all cleartext traffic
  except that loopback.
- No analytics, no crash reporting, no third-party endpoints.
