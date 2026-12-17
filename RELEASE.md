# 0.2.5.1 — Undertow patch (pairing-code null fix)

**The pairing screen said "null" — every time.** This patch finds the whole
chain and repairs it end to end.

## What broke

WhatsApp now enforces the client protocol version and terminated the
relay's every connection with 428 "Connection Terminated" before a pairing
code could be requested — the relay rode baileys 7.2.0, pinned to the old
version constant `[2, 3000, 1057620564]`. Every "Get linking code" tap
burned six retries against a dead socket. The relay then answered with JSON
`null` for the code field, and Android's org.json turns a JSON null read
through `optString()` into the literal text `"null"` — which the pairing
screen displayed as the code and persisted across relaunches.

## Fixed

- **Pairing codes issue again.** Relay upgraded baileys 7.2.0 → 7.2.3:
  protocol version `[2, 3000, 1058448691]`, the new companion-platform
  fields via `getPairingCodePlatform`, the one-byte pairing nonce, and
  stronger keep-alive during pairing. Connections hold; the pairing IQ
  round-trips — the 428 mass-termination is gone.
- **No more "null" on screen.** The relay emits strings, never JSON null
  (`code`, `error`, `pairError`, `jid`, `name`, `phone`); the worker entry
  no longer re-nullifies the Durable Object's empty strings; the app
  filters every relay string through a null-text guard before display or
  persistence, and clears a stale saved `"null"` code on relaunch.
- **Rate limits fail fast, in plain words.** WhatsApp rate-limits pairing
  requests per number; the relay stops hammering immediately on
  `rate-overlimit` / `not-registered` and the app shows:
  "WhatsApp is rate-limiting pairing — wait a few minutes, then get a new
  code."
- **Verified live.** Relay redeployed to exwa-relay.orubus.workers.dev and
  smoke-tested: sessions open, the pairing IQ reaches WhatsApp and returns
  the refusal an unregistered test number deserves — a round-trip the old
  relay never survived to see. Native core 28/28 tests green; both release
  APKs build and sign (CN=Orubus AI).

## Install

- In-app OTA: Settings → Updates (or re-open the app; v0.2.5 prompts the
  patch automatically).
- Direct: download `exwa-0.2.5.1.apk` below — sha256 pinned in
  exwa.pages.dev/ota/latest.json.
- Fresh identity (per-package state went sick): `exwa2-0.2.5.1.apk` installs
  alongside as a second, clean package.
