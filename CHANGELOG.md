# Changelog

All notable changes to exwa. Releases are tagged `v` + versionName; the APK
each tag produces is signed and pinned by sha256 in `site/ota/latest.json`.
Patches (bug fixes only) add a fourth number — see the Versioning section in
CONTRIBUTING.md.

## 0.1.6.1 — the all-versions startup fix (patch)

**No new features. One class of bug, killed at the root.**

After a storage wipe, every version of exwa — old and new, even ones that
had run fine before — wedged on the loading screen: "app not responding"
after a few seconds, then "app keeps closing", forever, surviving uninstall,
reinstall and reboot. The cause was never one APK; it was the one startup
path every APK shares, and the phone's storage layer going sick underneath
it.

- Fixed: Application onCreate no longer touches the disk. Creating the
  `exwa images / exwa documents / exwa videos` folders moved to a worker
  thread — on a wedged storage stack, `mkdirs` on the main thread froze the
  app before its first frame, which is precisely the "stuck on the loading
  screen" symptom. The loading screen now always advances, on any device.
- Fixed: the notification ledger (SharedPreferences) is read on a worker,
  not on the main thread at startup.
- Fixed: the real crash loop behind "app keeps closing". DataStore's
  corruption handler only covers corruption — a raw I/O error (disk full,
  sick storage) used to propagate straight into composition and crash every
  launch on every install. All prefs reads now degrade to defaults and log
  the reason; all writes are swallowed and logged. Prefs can no longer take
  the app down, whatever the disk does.
- New: the crash net. Every uncaught crash and every main-thread stall ≥5s
  (the ANR evidence Android never shows you) is dumped to a small on-device
  log with the exact stack. If exwa ever dies or freezes again, the reason
  is on the phone, not in a void.
- New: safe mode. Two broken launches in a row and exwa opens a plain,
  glass-free recovery screen — copy the diagnostic report with one tap, or
  reset exwa completely with one tap. The streak clears the moment the main
  thread proves responsive, so safe mode never sticks to a healthy phone.
- Hardened: backups no longer carry exwa's volatile state (session
  database, prefs, logs) onto a fresh install — a reinstall now always
  means a truly clean start.

## 0.1.6 — the background round

**Linking that survives you leaving the app.**

- Fixed: the app could sit on the home screen believing it was linked while
  nothing worked. `registered` is now flipped only when WhatsApp's edge
  actually accepts the link (the verdict on the final pairing IQ) — never
  just because we sent it. A rejected or half-finished pairing now resets
  itself and lands you back on the pairing screen with an honest error.
- Fixed: leaving exwa to type the code into WhatsApp could freeze the engine
  mid-handshake — WhatsApp answered "Logging in… → something went wrong".
  exwa now holds a wake lock for the whole linking window, and if the socket
  drops anyway it silently re-requests a fresh code for the same number
  within 2 minutes (a system notification carries the newest code).
- New: before a code is issued, a blurred glass popup asks you to turn on
  background activity — exactly the one setting that breaks linking when off.
- New: after the account links, a one-time popup: turn off notifications on
  your main WhatsApp and enjoy WhatsApp like never before.
- New: the session resumes the moment the network comes back — a
  connectivity callback nudges the engine instead of waiting out its backoff,
  and the loop still retries on its own for data toggles and airplane mode.
- Fixed: clearing storage could end in "app keeps closing" — a prefs file
  corrupted mid-write used to crash every launch; corrupt DataStore is now
  replaced with clean defaults, and a corrupt session store is moved aside
  and rebuilt instead of panicking in native code.
- New: the home is a 1:1 of WhatsApp on iOS — floating glass tab bar with
  live unread badges, the Chats screen (search pill, filter chips with
  counts, archived row, unread pills), blue outgoing bubbles on the chat
  wallpaper, the grouped You page, and liquid-glass long-press menus on both
  chats and messages (reactions + Reply / Copy / Delete).
- New: WhatsApp green is the default accent (blurple and 8 more stay
  switchable, monochrome still alternates ink/paper).
- New: `exwa images`, `exwa documents` and `exwa videos` folders are created
  automatically on first start.
- Site: fully mobile-friendly — every section reflows for a 360px screen.

## 0.1.5 — the link round

**Pairing you can actually finish.**

- Fixed: the login screen could sit at "Starting engine" forever on real
  devices — the app-wide network security config silently blocked the
  UI-to-engine loopback socket (cleartext `127.0.0.1`), so the UI never heard
  the engine and no pairing code could ever be requested. Loopback is now
  explicitly allowed; the engine socket connects on every device.
- Engine readiness is now dual-path: the UI asks the core over the socket
  first and falls back to a direct JNI round-trip, so a dead socket can never
  fake "engine starting" again.
- The engine probes the live web client version at startup (baileys-style
  sw.js fetch, hard-capped at 2.5s) and passes it into the handshake — the
  same trick the proven generators use; a stale advertised version is one of
  the few ways the edge stops answering pairing IQs.
- Engine start retries transient cold-boot failures and the status line
  self-heals (honest "Engine error — restarting" instead of a frozen pill).
- Pairing state (number, code, countdown) persists across app exit and
  return; the engine keeps the session alive in the foreground service.
- UI: removed the explanatory under-texts — plain title, plain flow.
- The wavy demarcation now flows (animated two-sine edge traced with the
  accent), replacing the static path.
- Accent system: Blurple default + Emerald, Aqua, Gold, Crimson, Fuchsia,
  Lavender, Mint, Moon Chrome, and Monochrome (pure black & white with
  alternating surfaces) — switchable in You → Accent, applied app-wide.
- Snapshots: half-typed numbers, chat drafts, status drafts and the last tab
  survive exit, backgrounding and process death.
- Version labels now read from the build config.

## 0.1.4 — the legibility round

- Login rebuilt as a full-screen ink/paper duotone with a wavy accent
  demarcation; full-screen country picker with search and alphabet sections.
- Blurple (Discord-referenced) replaced random colors as the default accent.
- Monochrome raptor-bubble mark across the app including the launcher.
- Glass engine captures the backdrop at 0.35x — ~90% lower per-frame GPU
  cost on the panels.
- Site/workflow repairs (branch filters, wrangler pin, OTA manifest pinning).

## 0.1.3 — the stall-proof round

- Pairing can never warm-stall again: readiness is gated on the core
  answering pings, not on the transport.
- Orubus UI library (v0.1.2) integration; full-screen liquid-glass login.
- Mono WhatsApp mark.

## 0.1.2 — pairing actually links

- libsignal DJB certificate verification (Montgomery→Edwards + sign bit) —
  the plain-Ed25519 check was rejecting real server certs.
- Baileys-7.2.1-exact wire form (JID pair to-attr, string-typed platform
  fields) — byte-parity fixture against the reference encoder.
- Non-blocking pairing RPC: the session loop no longer freezes mid-pairing
  (keepalive answered, frames read while a pairing reply is awaited).
- Ping-based readiness API, honest one-word errors, instant spinner on
  "Get linking code", all core I/O off the main thread (ANR killed).

## 0.1.1 — the feedback round

- Setup wizard (Material / Liquid Glass, switchable in You → Appearance).
- Liquid glass graphics library in-app (frost, sheen, sheets, chips).
- iOS-style country picker + pairing-code WhatsApp login.
- Notification engine (connect-on-data, dedup ledger, system notifications).
- Rust core: rustls TLS transport, codec/creds/dict, expanded session, 18
  unit tests.

## 0.1.0 — first build

- Native Android WhatsApp companion client with an on-device Rust engine:
  Noise handshake, multidevice session, pairing-code linking, SQLite session
  store, local loopback API.
