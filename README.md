# exwa — the WhatsApp client, rebuilt

**exwa** (package `app.orubus.exwa`) is a native Android WhatsApp client with a
Rust core and a liquid-glass Kotlin UI. The WhatsApp multidevice session runs
**entirely on-device** — no cloud relay, no server copy of your session.

**v0.1.2** · made by Orubus, not Meta.

- Download site: https://exwas.pages.dev (strictly a download page, not a frontend)
- Bot console: https://exwasbot.pages.dev (provisioning)
- App ID: `app.orubus.exwa` · min SDK 26 · target SDK 35

## Architecture

```
┌────────────────────────────────────────────────────────────┐
│ exwa.apk                                                   │
│                                                            │
│  Kotlin / Compose (liquid glass UI)                        │
│  ├─ Chats · Updates · Communities · Calls · You            │
│  ├─ Pair screen (phone → linking code)                     │
│  ├─ Long-press reactions, 3-dot menus, blur screens        │
│  ├─ Accent themes (Moon Chrome default, not WA green)      │
│  │                                                         │
│  ├─ ExEngineService (foreground, dataSync)                 │
│  │    keeps the core alive, boot receiver, sticky          │
│  │                                                         │
│  ├─ ExwaSocket (OkHttp WS client)  ◄──────────────┐        │
│  │    auto-reconnect, request/response + events   │        │
│  │                                                │        │
│  └─ OtaManager (exwas.pages.dev/ota/latest.json)  │        │
│       sha256-verified PackageInstaller updates    │        │
│                                                   │        │
│  Rust core  libexwa_core.so (JNI)                 │        │
│  ├─ crypto.rs   x25519/ed25519/HKDF/AES-GCM/CBC   │        │
│  ├─ noise.rs    Noise XX handshake + transport    │        │
│  ├─ proto.rs    protobuf + binary-node layer      │        │
│  ├─ store.rs    SQLite session store (app-private)│        │
│  ├─ status.rs   status quality + length bypass    │        │
│  ├─ api.rs      local WS API server :127.0.0.1    │        │
│  └─ session.rs  edge connect / pair / receive     ├────────┘
│         ▲ responses                          events         │
│         └───────────────────────────────────────────────────┘
└────────────────────────────────────────────────────────────┘
```

### In-app socket API

The core runs a WebSocket server on `127.0.0.1:<port>` that both the UI and
any bridge (exwabot later) connect to. Wire format:

```json
{"id":"r1","method":"messages.send","params":{"to":"...","text":"..."}}
{"id":"r1","ok":true,"result":{"id":"EXWA-...","status":"sent"}}
{"event":"message.new","data":{...}}
```

Endpoints: `ping`, `pair.request`, `pair.status`, `chats.list`,
`messages.recent`, `messages.send`, `messages.react`, `privacy.set/get`,
`status.post`, `status.plan`, `stickers.create`, `bot.cfg.get/set`.

### Privacy pipeline (on-device, default ON)

| Feature | What it does |
| --- | --- |
| Anti-delete | Deleted messages stay visible, marked "recovered" |
| View-once keeper | View-once media stays openable |
| No blue ticks | Read without sending read receipts |
| Ghost last seen | Your last seen never updates |
| Status bypass | Full quality + no length limit (see below) |
| Stickers with sound | Sticker creation keeps audio |

### Status quality + length bypass (`core/src/status.rs`)

1. **Quality bypass** — media is pre-encoded to the exact server-accepted
   parameters at max quality (4096px / JPEG q100 / CRF 14) and posted with
   recompression disabled, so WhatsApp never re-compresses it.
2. **Length bypass** — text over the 700-char cap is rendered into a
   full-resolution status image (image status has no text limit) and/or
   split into linked chunks.

The bypass plan is computed in the Rust core and exposed via
`status.plan` / `status.post`.

## Build

CI (`.github/workflows/android.yml`) does everything: cross-compiles the Rust
core for `arm64-v8a`, `armeabi-v7a`, `x86_64` with cargo-ndk, assembles a
signed release APK with credentials from repo secrets, uploads the artifact
and attaches it to GitHub releases for tags `v*`.

### Required GitHub secrets (already provisioned)

| Secret | Purpose |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | base64 of `exwa-release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | `exwa` |
| `ANDROID_KEY_PASSWORD` | key password |
| `CLOUDFLARE_API_TOKEN` | Pages deploys |
| `CLOUDFLARE_ACCOUNT_ID` | Pages deploys |

### Local build

```bash
# 1. Rust core → jniLibs
cd core
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -p 26 \
  -o ../app/src/main/jniLibs build --release

# 2. APK (needs Android SDK; keystore via env, see .env.example)
gradle :app:assembleRelease
```

## OTA updates

`OtaManager` checks `https://exwas.pages.dev/ota/latest.json`, compares
version codes, downloads the APK, verifies SHA-256 and hands it to
PackageInstaller. Bump `versionCode` in `app/build.gradle.kts`, update the
manifest JSON on the download page, tag a release.

## Protocol status (honest notes)

The Rust core compiles, ships real crypto (x25519/ed25519/HKDF/AES-GCM/CBC +
HMAC transport framing, 11/11 unit tests) and a working local API server,
SQLite store and engine service. The WhatsApp binary-node codec
(`on_frame` dispatch, full WAWebMessageProtobuf coverage, media upload) is
the remaining surface — marked `TODO(PROTOCOL)` in `core/src/session.rs` and
detailed in [PROTOCOL.md](PROTOCOL.md). It iterates against live servers;
the control flow, transport and storage layers it plugs into are done.

## Server-side slots (Supabase)

Free-tier slots reserved by Orubus: `exwa` project for client-side
server features, `exwabot` project for the bot. GitHub remains the source
of truth; Supabase only adds account slots. Nothing user-identifying is
stored — the pairing session never leaves the device.

## Roadmap

- [x] Liquid glass UI, all 5 tabs, long-press, 3-dot, blur, accents
- [x] Rust core + JNI + local API + engine service + OTA
- [x] Pairing-code screen
- [ ] Binary-node codec completion → live message send/receive
- [ ] Media pipeline (status images, sound stickers, background removal)
- [ ] exwabot console on exwasbot.pages.dev
