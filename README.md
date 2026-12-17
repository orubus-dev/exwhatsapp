<p align="center">
  <img src="site/logo192.png" width="72" alt="exwa logo" />
</p>

<h1 align="center">exwa</h1>

<p align="center">
  <b>WhatsApp on your terms — one Android app, one Rust engine, everything on your phone.</b><br>
  Link with a pairing code instead of a QR scanner — the channel is held open
  by the relay, so leaving the app while you paste the code can't kill the link.
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#use-cases">Use cases</a> ·
  <a href="#the-interface">Interface</a> ·
  <a href="#install">Install</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#security">Security</a> ·
  <a href="#contributing">Contributing</a>
</p>

<p align="center">
  <a href="https://github.com/orubus-dev/exwhatsapp/releases"><img alt="release" src="https://img.shields.io/badge/release-v0.2.4_Confluence-5865F2?style=flat-square"></a>
  <img alt="platform" src="https://img.shields.io/badge/Android-8.0%2B-14181F?style=flat-square">
  <img alt="core" src="https://img.shields.io/badge/core-Rust%20%2B%20JNI-DEA584?style=flat-square">
  <img alt="ui" src="https://img.shields.io/badge/UI-Jetpack%20Compose-5865F2?style=flat-square">
  <a href="LICENSE"><img alt="license" src="https://img.shields.io/badge/license-MIT-23A559?style=flat-square"></a>
</p>

---

## What is exwa?

exwa is a native Android companion client for WhatsApp built on the official
multidevice protocol. Your WhatsApp account links to exwa the same way it
links to WhatsApp Web — except exwa runs the whole session inside the app: a
Rust engine compiled into the APK speaks the Noise handshake, the binary-node
protocol and the Signal-style key exchange directly with WhatsApp's edge
servers. No QR scanner on another screen. No desktop browser. No middleman
server.

Type your phone number, the relay on exwa.pages.dev opens a real WhatsApp
companion connection and shows the linking code, you paste it into WhatsApp →
Linked devices — and the channel stays alive on the server the whole time, so
"something went wrong" can't happen. When WhatsApp accepts, the finished
session is handed to the app exactly once and lives in your pocket from then
on.

## Use cases

- **Link without a second device.** The QR flow needs a browser or desktop
  open on something else. exwa needs only your phone: country code, number,
  8-character code pasted into WhatsApp — done.
- **Keep the session when the app is gone from sight.** The ex engine is a
  foreground service that survives app switches, screen locks and reboots
  (boot receiver + sticky service). You can paste the code into WhatsApp while
  exwa sits in the background; come back and the link is already complete.
- **Read what others can't.** Anti-delete keeps messages that were "deleted
  for everyone" visible, marked as revoked. View-once media can be opened as
  many times as you like.
- **Quiet receipts.** Hide blue ticks and ghost your last-seen while still
  chatting from the session.
- **Say more.** The status pipeline pre-encodes text/media at maximum quality
  and chunks long posts past WhatsApp's length cap — exwa plans the strategy
  locally before anything is sent.
- **Own your updates.** In-app OTA against a manifest you can read
  (`ota/latest.json`, sha256-pinned) — no store gatekeeper, no surprise
  binaries.

## The interface

exwa is deliberately **monochrome first**: ink-black and paper-white surfaces,
one accent color, and a flowing wave that never stops moving.

- **Pairing screen** — full-screen duotone. The top half is ink: brand,
  the *Link your WhatsApp* title and the country bar. The bottom half is
  paper: the number field and the accent call-to-action. The halves meet in a
  live, drifting wave traced with the accent — material 3 motion, not a static
  divider.
- **Country picker** — full screen, searchable, alphabetized, dial codes for
  every region.
- **Accent system** — Blurple (Discord-referenced `#5865F2`) by default, plus
  Emerald, Aqua, Gold, Crimson, Fuchsia, Lavender, Mint, Moon Chrome — and
  **Monochrome**, which alternates pure black & white across surfaces.
  Accents live in *You → Accent* and recolor the wave, CTA, cursors and
  highlights app-wide.
- **Surface languages** — Liquid Glass (the Orubus glass engine: real blur +
  refraction) or flat Material, switchable in settings. The login screen
  always stays shader-free so it is instant on every device.
- **Everything you leave behind is kept** — half-typed numbers, drafts,
  pairing codes, last tab, accent and theme choices: exwa snapshots them as
  you go, so leaving and returning changes nothing.

## Features

| | |
|---|---|
| Pairing-code login | no QR scanner needed; code in seconds, paste in WhatsApp |
| Background session | foreground engine service, boot receiver, sticky restart |
| Privacy pipeline | anti-delete, view-once unlock, no blue ticks, ghost last seen |
| Status bypass | quality + length caps handled locally before upload |
| Sticker maker | image (+ optional audio) to WhatsApp sticker |
| Notifications | native system notifications from the live event feed |
| Snapshot restore | inputs, drafts and settings survive process death |
| OTA updates | sha256-pinned manifest, in-app PackageInstaller flow |
| Accent themes | 8 accents + monochrome alternation, persisted |

## Install

**Download** — grab the latest signed APK from
[Releases](https://github.com/orubus-dev/exwhatsapp/releases), or open
[exwa.pages.dev](https://exwa.pages.dev). The release page and the OTA
manifest both pin the sha256; verify what lands on your phone.

**In-app updates** — *You → Updates (OTA) → Check* pulls the pinned manifest
and installs through the system PackageInstaller.

**Build from source**

```bash
# Rust core for the ABIs you ship
cd core
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 --platform 26 \
  -o ../app/src/main/jniLibs build --release

# Kotlin app (JDK 17, Android SDK 35)
cd .. && ./gradlew :app:assembleRelease
```

Debug builds get a `.debug` application id and install alongside release.

## How it works

```
app/                          Kotlin · Jetpack Compose
├─ MainActivity               root composition + bottom nav
├─ engine/ExEngineService     foreground service that owns the core
├─ engine/PairRelay           client for the linking relay (server-held pairing)
├─ data/ExwaSocket            auto-reconnecting WS client to the core
├─ data/CoreBus               app-wide handle: requests + live events
├─ data/ExwaPrefs             DataStore — settings, drafts, snapshots
├─ ui/screens/                Pair, Chats, Updates, Communities, Calls, You
├─ ui/components/             shared, decoupled pieces (wave, top bar, avatar)
├─ ui/glass/                  liquid-glass shim over the Orubus UI library
├─ notify/                    system notification engine
└─ ota/                       manifest check + PackageInstaller install

core/                         Rust · compiled to libexwa_core.so (JNI)
├─ noise.rs                   Noise_XX_25519 handshake + pinned cert verify
├─ codec.rs                   WA frame codec + binary-node (de)serialization
├─ proto.rs                   protobuf messages (handshake, payloads, certs)
├─ crypto.rs                  x25519 / ed25519 (DJB) / HKDF / AES-GCM / PBKDF2
├─ session.rs                 connect, keepalive, pairing flow, event feed
├─ store.rs                   SQLite session store (app-private storage)
├─ status.rs                  status planning / quality bypass
└─ api.rs                     local WS API the UI talks to (127.0.0.1 only)

site/                         Cloudflare Pages landing + OTA manifest
├─ functions/api/pair/        /api/pair/* — proxy into the exwa-relay worker
└─ link.html                  full pairing flow from any browser
relay/                        exwa-relay Worker — the WhatsApp pairing channel
├─ src/pair-do.js             one Durable Object per linking session
└─ src/ws-shim.js             workerd WebSocket shim (Baileys-compatible)
site-bot/                     bot console page
```

The Kotlin UI never touches the WhatsApp protocol — it speaks a small JSON
API to the engine over loopback. The engine never touches Android UI — it
speaks WhatsApp multidevice over WSS. Each layer is independently testable;
the Rust core carries 22 unit tests including a byte-parity fixture against
the reference encoder.

## Security

- **No servers.** There is no exwa backend. The engine connects from your
  phone straight to `web.whatsapp.com` with the web origin; the local API
  binds `127.0.0.1` inside the app process only.
- **Pinned certificates.** The Noise handshake verifies WhatsApp's server
  certificate chain against the pinned root public key (libsignal DJB
  scheme) before any transport frame is trusted.
- **Session stays local.** Identity keys, prekeys and registration data live
  in an app-private SQLite store. Preferences and drafts live in
  app-private DataStore. Nothing is backed up to any exwa infrastructure —
  there is none.
- **Honest updates.** OTA releases pin sha256 in a public manifest; the
  installer verifies before handing the package to the OS.
- See [SECURITY.md](SECURITY.md) for reporting policy and
  [the changelog](CHANGELOG.md) for how each release changed the security
  surface.

## FAQ

**Is this official?** No. exwa is an independent companion client by
[Orubus](https://github.com/orubus-dev), not affiliated with WhatsApp or Meta.
WhatsApp does not license third-party multidevice clients; automated or
non-official use sits outside their Terms of Service and carries real risk of
account suspension. Use it on your own number, at your own risk, for
personal and educational purposes.

**Does exwa read my chats?** exwa processes your messages on your phone
because it *is* your linked device. No copy, log or relay exists beyond the
app-private store on the device.

**Why does WhatsApp show a "linked device" named Chrome (Linux)?** The
engine presents itself with the same platform identity every WhatsApp Web
companion uses — that is what the pairing flow validates against.

## Reporting

Something broke, something looks wrong, something should exist:

- **Bugs** — open a GitHub issue with the bug template (what happened, what
  you expected, build/version from You → Updates, logs from `adb logcat -s
  exwa-core` if you can get them).
- **Feature requests** — open an issue and describe the behavior, not the
  implementation.
- **Security** — never in public issues. Email **orubusdev@gmail.com**
  directly; see [SECURITY.md](SECURITY.md) for scope and what to include.
- **Everything else** (coordination, early ideas, questions) — the
  maintainer's direct line is **orubusdev@gmail.com**.

## Contributing

Issues and PRs are welcome — read [CONTRIBUTING.md](CONTRIBUTING.md) first
for the ground rules (component decoupling, honest error copy, test parity).
Security matters go to [SECURITY.md](SECURITY.md), never public issues.

## License

[MIT](LICENSE) — free to use, study, fork. WhatsApp is a trademark of its
owner; this project is neither endorsed by nor affiliated with it.

---

<p align="center">
  made by <b>orubus</b> — not Meta
</p>
