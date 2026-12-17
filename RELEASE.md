# 0.2.5 — Undertow (major)

**The server does the deep work. Undertow is the release where the linking
relay stops being a handshake relay and becomes the history carrier: while
the user pastes the code into WhatsApp, the server stays linked and captures
the entire message history, and only hands the app a session that is already
fully synced.**

ChatGPT's history-sync branch had the right architecture and a dead
implementation: the `syncing` phase was never entered, `exportHistory()` was
never called, and `/claim` returned credentials while `storage.deleteAll()`
destroyed every captured batch behind it. Linking therefore stalled 1-3
minutes and failed intermittently — the app claimed sessions whose history
was mid-flight or wiped. Undertow finishes the design and makes it real.

### New
- **The server carries the history.** On link, the relay enters a real
  `syncing` phase: it stays WhatsApp's companion (`syncFullHistory`) and
  captures every `messaging-history.set` batch — chats, contacts, messages —
  into durable storage. The claim stays gated until the stream settles
  (22s quiet / 8s after a complete-paused status), with a 45s floor for
  quiet accounts and a 5-minute hard ceiling. `/claim` then returns
  credentials AND the captured history in one response.
- **The core imports relay history into SQLite.** Decoded WebMessageInfo
  batches enter the exact same schema as live messages (upsert chats,
  contacts, messages, last-message previews only when newer), so the app
  opens on a filled chat list. Statuses, communities and calls ride the
  same session handoff and keep flowing live afterwards.
- **The sync you can see.** The pairing screen shows live capture progress
  and lands on "Linked — N chats / M messages imported"; the site's link
  page shows the capture percentage too. No more staring at an empty list.
- **Liquid glass lens — ported from BitChord.** BitChord vendors
  Kyant0/backdrop v2.0.0, the iOS-26 liquid-glass engine; exwa's per-panel
  AGSL shader now carries its optics: seven-tap spectral dispersion with
  corner-product weighted intensity, depth-tipped gradient with Kyant's
  gradRadius, directional highlight with pow falloff, unclamped refraction
  amount. Exwa extras stay: rim-weighted wobble, tint, saturation lift,
  hairline rim, top inner shadow, anti-banding grain.

### Fixed
- **Linking stalled 1-3 minutes and failed on retries.** The dead sync gate
  meant claims raced an open relay socket; the relay also kept its
  WhatsApp connection open until claim, so the edge could answer the app's
  first connect with a 409. The gate is real now and the relay frees the
  device slot the moment history settles, before the claim is served.
- **Mid-sync drops no longer lose batches.** A channel drop during
  `syncing` resumes the same capture (bounded restarts, storage preserved)
  instead of falling into the pairing-reconnect path; a 75s quiet check in
  the durable alarm covers DO timer eviction.
- **Stale engine sockets.** A credential handoff or explicit reconnect now
  interrupts an already-open core cycle instead of waiting for it to die
  ("reconnect requested"); the app-side request path waits for the engine
  port AND the WebSocket handshake instead of failing the first UI call.
- **One-time prekeys survive failed decryptions.** The lookup no longer
  deletes the key before Signal successfully authenticates the
  PreKeyMessage — a transient delivery stays retryable; the key is
  consumed only after plaintext is established.
- **Dock geometry.** The floating dock keeps its distance from both screen
  edges (72% width cap), the selected lens sits centered under the icon
  with its own glass panel, the softer specular no longer reads as a light
  streak, and the navigation divider line is transparent on older Androids.
