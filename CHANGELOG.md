# Changelog

All notable changes to exwa. Releases are tagged `v` + versionName; the APK
each tag produces is signed and pinned by sha256 in `site/ota/latest.json`.
Patches (bug fixes only) add a fourth number — see the Versioning section in
CONTRIBUTING.md.

## 0.3.34 — Resonance

- Integrate the Duck AI 0.5.0 Android SDK and its live WebRTC voice mode, with per-account voice selection.
- Include the playback, call controls, messaging and Status changes since Sonar. See [release notes](RELEASE.md).

## 0.3.24.1 — Opaline

- Wake the Status queue on enqueue, manual retry and reconnect. Retain privacy and account checks.
- Keep the current conversation during Android font size changes. Split the chat layout and contextual menu for Android 10 compatibility.
- Preserve long-press actions over quotes and preview the selected wallpaper with an adjustable fade.

## 0.3.24 — Opaline

- Choose from three new signature themes and their original wallpapers. Preserve existing layout and conversation choices.
- Add directional transitions for tab navigation, photo viewing and settings. Honor reduced motion.
- Reduce repeated mascot shading, tab recomposition and video decoding. Retry blank green video thumbnails.
- Refresh recently watched Status cache entries and evict older ones while Updates stays open.

## 0.3.23 — Solstice

- Show outgoing receipt icons beside the chat preview, and keep drafts and hidden chats private.
- Resolve saved names for group authors, alerts and Status. Fall back to available profile names.
- Enlarge profile photos and open a full-screen chat settings page with four sections.
- Refine the header fade and blur. Reuse downloaded Status media in each account’s private cache.

## 0.3.22 — Solstice

- Show outgoing text immediately, wake the account sender on new work and reconnect, and keep one message row as its receipt changes.
- Improve Status reception, sequential uploads, saved privacy choices and variable-speed playback.
- Add ordered media selection, inline previews, adaptive photo viewing, richer quoted replies and local sticker management.
- Separate composer preferences for each interface, soften scrolling behind controls and improve notification replies, mute durations and background voice playback.
- See [Solstice release notes](https://github.com/orubus-dev/exwhatsapp/releases/tag/v0.3.22) for upgrade instructions and limitations.

## 0.3.1.2 — Eclipse

- Recover interrupted pairing transfers for the same installation and account slot. Erase encrypted retry data on confirmation or expiry.
- Report consumed sessions with a fresh-link recovery path. Keep older clients on their original one-time handoff.

## 0.3.1.1 — Eclipse

- Acknowledge received status traffic separately from views. Verify the participant before treating a status as a replay and distinguish replays from failed chat decryptions.

## 0.3.1 — Eclipse

- Make voice and video calls between exwa devices over WebRTC. Include an in-app prompt and notification controls.
- Show shared presence in open chats. Add inactive delivery receipts and keep incoming read receipts visible.
- Keep ordinary received attachment details after remote deletion. Export local copies from messages and media viewers.
- Bound the startup version probe even when network resolution stalls.

## 0.3.0 — Eclipse preview

- Add three separate account slots, a switcher and last-used account routing without changing the original data path.
- Label dock destinations and separate Orubus AI from the main tabs.

## 0.2.9 — Prism (local Lab preview)

- Draft group polls, vote by quoted number and count one latest visible reply per known participant.
- Create an eight-second sound clip from a photo and audio. Export a square MP4 with AAC audio.
- Pass a selected photo or video and caption to WhatsApp for audience selection and status confirmation.

## 0.2.8 — Afterglow (local Lab preview)

- Play video updates and authenticated chat videos. Save available media from one conversation in a ZIP. Add offline English voice transcription and MP4 compression.
- Add a call picker and incoming call card with a WhatsApp handoff, theme presets, launcher icons, reaction palettes and photo wallpapers.
- Protect the linking screen, mark pairing clipboard data sensitive and omit credentials and numbers from linking notifications.

## 0.2.7.1 — Aurora (local link repair)

- Validate both companion signatures, require message keys and check the account before changing a link.
- Keep history and replace old session keys together in a transaction. Retire legacy workstation relay overrides.
- Reject sending through a broken identity. Keep message delivery status from regressing after early receipts.

## 0.2.7 — Aurora (local Lab preview)

- Add the privacy hub controls, chat locks, notification preferences, local message tools, group settings and media studio described in PRISM.md.
- Validate Android Opus recordings, normalize their Ogg container and use verified upload responses.

## 0.2.6.6 — Moonrise (local messaging patch)

- Send edits, reactions and revocations through the multidevice sender and require acknowledgment.

## 0.2.6.5 — Moonrise (messaging patch)

- Preserve case-sensitive request IDs in the binary codec. This prevents replies to device, key and contact queries from being lost.
- Distinguish failures before transmission from unconfirmed sends. Refresh an open chat after reconnect and history import.
- Retry contact matching after a failed lookup without sending the phone's address book.

## 0.2.6.4 — Moonrise (sync patch)

- Drain WhatsApp’s offline queue after reconnect so live traffic can resume.
- Acknowledge device copies, group deliveries and receipts at the original address. Avoid retrying saved messages and preserve read status.
- Keep the UI event stream running while sends await acknowledgment. Report the session online only after authentication.

## 0.2.6.3 — Moonrise (review patch)

- Verify secure relay availability before starting a link. Validate handoff fields and limit malformed requests.
- Encrypt direct messages separately for each recipient and linked device. Bound decryption retries and compressed contact responses.
- Add encrypted group text, quoted replies and voice note submission. Check membership, posting privileges and member devices before sending. Wait for server acknowledgment.
- Resolve missing numbers for existing conversations using WhatsApp-provided identifiers. Recognize local-format saved contacts by full international number.
- Keep the saved name, phone and distinct profile name together in direct chats.

## 0.2.6.2 — Moonrise (review patch)

- Repair live message decoding and direct session establishment. Wait for send results and preserve drafts on failure.
- Add swipe replies, voice notes, profile previews, phone matching and group sender labels.
- Refresh existing participants through signed-in group metadata. Preserve explicit identity pairs and signed companion identity during future transfers.
- Authenticate the local socket. Keep received text on remote revocation when anti-delete is enabled.
- Add incoming call alerts, optional status alerts and a notification permission prompt. Use Android’s remote messaging foreground service on Android 14 and newer.

## 0.2.6.1 — Moonrise (review patch)

- Show only conversations with displayable messages in Inbox and All. Keep empty entries under No history and list archived conversations separately.
- Load older messages on scroll, show available sender names and numbers, and support local names and optional contact matching.
- Render static and animated stickers on supported devices. Verify downloaded media before decoding and cache encrypted bytes.
- Reuse glass effects, share chat list reads and maintain the live event socket independently of history browsing.
- Stop interpreting normal updates and quick service restarts as repeated crashes.

## 0.2.6 — Moonrise (unreleased)

- Keep the pairing socket through history import preparation. Correct storage iteration, protect active links and show import counts.
- Fix a crash when a chat ID produces a negative avatar palette index.
- Group Chats, Updates, Communities and Calls in a glass dock. Open settings from the top right and Orubus AI from its own button.
- Review selected text before sending it to Orubus. Choose a wallpaper, browse recent text statuses and confirm status publication in WhatsApp.

## 0.2.5.4 — The relay stops shooting itself (bad-request at the root)

**The server maintains the connection; Baileys on the server generates the
code.** The bug was *how* the server asked: the pairing IQ fired ~300ms
after the QR stage — mid-provisioning — and WhatsApp answered `bad-request`,
which the UI printed as "That number is not registered on WhatsApp" for
perfectly real numbers. After the failure a re-armed timer fired more IQs
until `rate-overlimit`. Now: the relay waits for the registration stage,
settles 2s (the botexcalibur recipe), asks once per attempt with a hard
4-IQ channel budget and zero re-arms from terminal phases; refused numbers
cool down 45s at the registry on the same sid; rate-limited numbers keep
the 90s cooldown. App-side: the number is assembled in one place (trunk
zero dropped, pasted full numbers never double-glued, impossible lengths
refused locally), the false "Reaching WhatsApp" pill is gone, and a slow
opening says so after 20s. Verified live: 234 809 277 3002 — the number
that failed all day — issued a clean code on the first settled request.

## 0.2.5.2 — Undertow patch (the pairing spinner + channel deaths)

**The spinner died before the answer did.** Tap "Get linking code" and the
button spun only until the relay's first state poll said "issuing" — then
the spinner stopped with no code on screen and no error. Users read that as
a dead tap and clicked again, and again; every click fired a fresh
requestPairingCode at WhatsApp until the account tripped rate-overlimit,
and minutes later the honest failure ("Channel closed", a bare "Try again")
surfaced to an already-burned number.

### Fixed
- **The spinner rule.** The pairing button spins from the tap until a code
  is on screen or a real error lands — never a dead gap in between. Errors
  and a stopped spinner always arrive together; a spinning button cannot be
  re-clicked, so a waiting channel can no longer be rate-limited by its own
  user. The rule holds across relaunches: a restored channel without a code
  keeps the CTA busy while it is checked.
- **Transient channel deaths reopen silently.** A dropped or never-issued
  channel is a normal event on WhatsApp's edge, not an error for the user:
  the app now reopens the channel (depth-bounded to two reopens) while the
  spinner keeps running. Rate limits, unregistered numbers and logged-out
  devices stay terminal and surface immediately.
- **Honest failure copy.** The bare "Try again" fallback is gone: every
  failure class names what happened and what to do — "WhatsApp didn't issue
  a code — tap to try again", "The channel to WhatsApp dropped — tap to
  reopen it", "WhatsApp is rate-limiting pairing — wait a few minutes, then
  get a new code", and a catch-all that owns the hiccup instead of blaming
  the user.
- **Transport retries.** A flaky moment reaching the relay ("Relay
  unreachable — Failed to connect to exwa.pages.dev…") no longer lands as
  an error on the first packet loss; the start call retries twice while the
  spinner runs. OkHttp's raw exception text never reaches the screen.
- **The status pill belongs to the pairing effort.** The engine ping loop
  used to stomp the relay's status line every 1.5 s; now it only fills the
  quiet moments. A hung engine socket can no longer freeze the pill or the
  self-heal loop — pings are bounded by a 4-second timeout.
- **The relay stops hammering itself.** A requestPairingCode that resolved
  empty (baileys timeout) fell through the old retry loop with no delay —
  six rapid-fire IQs straight into WhatsApp's rate limiter. Every retry
  path now waits its turn, a dead socket is re-established between
  attempts, two bounded extra rounds follow a fully stalled issuing, and
  mid-pairing connection drops get six reconnects instead of four.
- **The website gets the same rules.** exwa.pages.dev/link retries a
  failed channel open twice before showing anything, and a dead channel
  shows "Start a new link" right where the user is looking instead of
  leaving the code card stranded.

## 0.2.5.1 — Undertow patch (pairing-code null fix)

**The code on the pairing screen said "null" — every time.** Three defects,
one visible: WhatsApp enforced a new protocol version and terminated the
relay's every connection (428 "Connection Terminated") before a code could
be issued; the relay then answered with JSON `null` for the code field; and
Android's org.json renders a JSON null with `optString()` as the literal
text `"null"` — which the pairing screen printed as the code and saved.

### Fixed
- **Pairing codes never issue again.** The relay rides baileys 7.2.0 →
  7.2.3: WhatsApp's client version constant moves to
  `[2, 3000, 1058448691]`, pairing requests carry the new
  `companion_platform` fields through `getPairingCodePlatform` and the
  one-byte `link_code_pairing_nonce`, and a mid-pairing keep-alive no
  longer drops the channel. Connections hold and the pairing IQ
  round-trips — the 428 mass-termination is gone.
- **The "null" code on screen.** The relay never emits JSON null in a
  pairing response anymore (`code`/`error`/`pairError`/`jid`/`name`/`phone`
  are always strings), the worker entry no longer re-nullifies the DO's
  empty strings, and the app filters every relay string through a
  null-text guard before display or persistence — a stale saved `"null"`
  code is cleared on relaunch.
- **Rate limits fail fast, with a human message.** WhatsApp rate-limits
  pairing-code requests per number; the relay stops hammering on
  `rate-overlimit`/`not-registered` immediately and the app says plainly:
  "WhatsApp is rate-limiting pairing — wait a few minutes, then get a new
  code."
- **Smoke-tested end to end.** Relay redeployed and verified live: the
  session opens, the pairing IQ reaches WhatsApp and comes back with the
  refusal a fake test number deserves — the code path the old relay never
  survived to see. Core: 28/28 tests green; both release APKs build and
  sign (CN=Orubus AI).

## 0.2.5 — Undertow (major)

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

## 0.2.4 — Confluence (major)

**The streams finally flow together. Confluence is the release where the
sync actually lands: every incoming message class — direct chats, groups,
communities, statuses, calls, media, history — decrypts and reaches the
screen, and the liquid glass is a real optical material, not a border.**

The bug that ate every incoming message was a key-handoff hole in the relay:
the linking relay exported the noise key, the identity key and the signed
prekey — but none of the ONE-TIME prekeys its registration had uploaded to
WhatsApp. Every inbound PreKeyMessage (the first message from any contact,
the server's re-encryption after a retry, sender-key distributions, history
delivery) is encrypted to exactly one of those one-time prekeys. The app
held none of them, so nothing inbound ever decrypted: messages never came,
chats never filled, statuses never appeared. They now travel with the
session handoff and are installed at import.

### Fixed
- **Messages arrive.** The relay's `/claim` export now carries the full
  one-time prekey set (`prekeys: [{id, private}]`), and the core installs
  each under the exact store key the inbound-PreKeyMessage lookup reads.
  First-contact messages, retries, sender-key distributions and history
  sync all decrypt from the first connected minute.
- **Signed-prekey race at import.** The signed-prekey lookup pref was only
  written during the first post-connect prekey upload — a message landing
  before that upload (or after a failed one) found no signed prekey and
  died. The adopted session installs it at import, together with the
  one-time prekeys.
- **Retry receipts were ignored by the edge.** A bare `retry` receipt does
  nothing; the server re-encrypts a message only when the receipt carries
  our registration id and a decryption error class (whatsmeow parity).
  With that in place, any stanza we cannot decrypt — a peer session the
  relay had and we did not, a group sender key pending re-distribution —
  comes back re-encrypted as a PreKeyMessage we CAN decrypt. Sessions and
  sender keys rebuild organically; chats, groups, communities, statuses
  and calls flow without manual repair.
- **Media and history blobs failed their MAC check.** Two long-standing
  decryption bugs in the media pipeline: the HKDF info string must use
  WhatsApp's class names ("WhatsApp Image Keys", "WhatsApp History Keys"
  — not the wire ids), and the 10-byte MAC covers iv‖ciphertext (no IV
  prefix in the file layout, no 16-byte skip). Photos, videos, voice notes,
  documents and history chunks now verify and decrypt.

### New
- **Liquid glass v3 — the real material.** The old glass set one shared
  RenderEffect on one shared layer and reset it to null before Android
  synced frame properties, so every panel drew the raw upscaled backdrop —
  glass that read as a border. The new engine gives every panel its OWN
  graphics layer that records the shared backdrop and keeps its effect
  permanently: real backdrop blur chained into an AGSL shader — rounded-rect
  SDF lens refraction with chromatic dispersion, specular rim + thickness
  hairline, travelling sheen, saturation lift and anti-banding grain, at
  0.35× capture scale. API 33+ runs the full pipeline; below that, and on
  any shader-compile failure, the library's frost tier takes the panel.
- **The site survives a failed stylesheet fetch.** Critical layout/theme
  styles are inlined in the document head, and asset URLs are versioned —
  a flaky connection can no longer render exwa.pages.dev as unstyled HTML
  with a giant legacy icon.

## 0.2.3 — Tideglass (major)

**The session behaves like the tide — it goes out, it always comes back.
Tideglass is the release where nothing can silently log you out, the sync
runs the moment login is confirmed, and the glass is finally visible.**

Three separate failure paths were all converging on one symptom — "the app
logged me out and my chats are gone": a startup reconciliation that flipped
`linked` off after one cold engine read, a 409/440 conflict handler that
destroyed credentials WhatsApp still considered valid, and a session-store
recovery that moved the whole SQLite store aside on a transient lock. All
three are gone. Offline is now the easy case: with zero network the app is
exactly as you left it — linked, chats loaded, fully usable.

### Fixed
- **Going offline no longer logs you out.** The engine's startup
  reconciliation compared prefs against `pair.status` seconds after boot and
  one failed read wiped the session flag. That auto-unlink path is deleted;
  the ONLY event that can return the app to the login screen is the edge's
  own verdict (`pair.failed` / reason=unlinked) — WhatsApp actually
  rejecting the device. A lost connection is a lost connection, not a
  logout.
- **The conflict race that ate sessions.** A `stream failure` with 409/440
  (device slot taken over — a stale relay socket signing off late, or two
  engine instances racing) used to reset `registered=false` and destroy the
  credentials while WhatsApp still had the device registered. Conflicts now
  reconnect like Baileys and whatsmeow do; only a real unregistration
  (401/403 with an explicit logged-out verdict) resets. The relay's pairing
  socket also signs off within 400ms of the link landing, so the app's
  first connect never collides with it.
- **The session store survives a process kill.** `Store::open` moved the
  whole store aside on the FIRST open failure — a transient WAL lock right
  after a kill erased the credentials. Three spaced retries now run before
  any recovery.
- **Real profile, no placeholders.** The You page shows the account's
  actual WhatsApp display name and avatar — fetched from the live session
  (`w:profile:0`), cached in the store, shown offline too. The
  "++234…" double-plus number bug is fixed for good.
- **Liquid glass you can see.** The drawn-frost tier was a near-invisible
  0.05 wash — panels read as "just a border". Every tier now renders a real
  translucent slab: depth shadow, strong frost, bright bevel, specular wash
  (orubus-graphics-ui v0.3.0). A GPU hiccup degrades ONE panel to frost
  instead of silently flattening everything; the blur radius has a floor.
- **Light mode is global.** Screens hardcoded the dark replica ink no matter
  the theme — light mode only ever reached the system bars. Every surface
  (chats, chat, you, bubbles, chips, menus, composer) now resolves through
  one theme palette with proper text contrast in both inks.
- **The send button follows your accent.** The chat composer carried a
  hard-coded WhatsApp green; your accent is the accent.

### New
- **Log out, properly.** A real Log out row in Settings with a confirmation:
  wipes the local session, generates a fresh identity for the next link,
  returns you to the login screen. `session.logout` in the core.
- **Icon-only tabs.** The labels under the bottom tabs are gone; the pill
  shrinks and breathes, the liquid blob still glides on spring physics.
- **The black bottom bar is gone.** Edge-to-edge with no enforced navigation
  contrast — the app draws behind the gesture strip in both themes.
- **This site wears the real mark.** The monochrome shark-bubble icon on
  every favicon, touch icon and header — same as the repo.

## 0.2.1 — Phaseless Sky (major)

**The chats land. Phaseless is the release where linking finishes the job it
started: the pairing completes, the history arrives, and the screen stops
being a demo.**

The symptom was exact and reproducible: the code goes in, the phone accepts
it, "You're linked" — and then "No chats yet", forever. The cause was the
end of the handshake nobody answered. The primary phone ships the first
history chunk inline inside the encrypted protocol message, and it waits for
two receipts — `peer_msg` and `hist_sync` — before it considers the
bootstrap delivered. exwa read neither the inline payload nor sent the
receipts, so the transfer never settled. Both are handled now, byte-for-byte
like the reference protocol.

### Fixed
- **Chats actually sync.** The `HistorySyncNotification` carries an inline
  bootstrap payload (field 11) that was silently dropped — every history
  download then ran off an empty `directPath` and failed. The inline chunk
  is consumed directly (zlib → `HistorySync`), with the CDN blob path kept
  for the chunks that follow.
- **The bootstrap settles.** Every peer-protocol stanza (category "peer")
  now gets its `peer_msg` receipt, and every history-sync notification its
  `hist_sync` receipt — the phone stops re-sending and marks the device
  caught up.
- **A dead edge is a reconnect, not a hang.** A NAT-dead socket kept the
  session "connected" while nothing flowed; three silent keepalive windows
  now force a clean reconnect, and codes are re-issued automatically inside
  the 2-minute pairing window (that part shipped earlier and now actually
  has a reason to work).
- **The back button navigates.** Out of a chat, from any tab back to Chats —
  it no longer exits the app from anywhere.
- **Liquid glass, actually liquid.** The old lens bent the backdrop a
  fraction at the rim with a radial smear. The new engine (orubus-graphics-ui
  v0.2.0) refracts through a signed-distance lens with the circle-map
  falloff, splits channels along the bend (dispersion), tips the gradient
  toward the panel center (depth), and wraps a specular rim plus a hairline
  thickness cue on the true silhouette. Wobble is rim-weighted; the interior
  stays stable.
- **The tab bar is one element.** No black bars, no static selection fills —
  the selected pill glides under the icons on spring physics, and the bar
  itself is the refracting glass.

### New
- **The linking channel is a relay.** exwa.pages.dev is an endpoint now, not
  only a download page: `/api/link/state` (KV-backed) and `/link` mirror the
  pairing channel live — phase only, never the code, never keys. The app
  checkpoints every phase change (code · linked · failed) so a return to the
  app resumes an in-flight pairing instead of starting cold, and you can
  watch the channel from any browser while you paste the code elsewhere.
- **Background persistence, verified end to end.** Foreground engine service
  (`dataSync`, own `:engine` process) + partial wake lock for the whole
  linking window + the battery-exemption gate before a code is requested +
  instant reconnect when data returns.
- **Privacy in one page.** Anti-delete, view-once keeper, no blue ticks,
  ghost last seen, status bypass, sound stickers, app lock, hidden previews,
  screenshot shield, incognito status, unknown-call filter, DND window,
  scheduled profiles, per-contact privacy — all under **You → Privacy**.
- **Release notes like these, on every release** — majors named, patches
  numbered.

12,976,432 B
## 0.2.0 — Astral (major)

**The demo is gone. exwa 0.2.0 speaks the WhatsApp wire protocol for real.**

Everything before this release could connect; Astral is the release where
linking completes and real chats land. A wrong HKDF label in the pairing
handshake ("adv_secret" vs an empty info string) made the device-identity
HMAC check fail at the exact moment your phone confirmed the code — that
was the "Couldn't link device · Something went wrong" bubble on every
attempt. Fixed, and the entire end-to-end stack behind it now exists.

### Fixed
- **Linking completes.** The adv-secret derivation now matches the
  protocol byte-for-byte (`HKDF(sharedEphemeral ‖ sharedIdentity ‖ random,
  info="adv_secret", 32)`); the signed device identity verifies, the
  companion_finish verdict flips the account to linked, and the phone
  shows success instead of the error bubble.
- The demo layer is deleted. Calls, Communities and Updates read real
  data from the session (call log, group chats, contact statuses) and
  show honest empty states when there is nothing yet.

### New — the real client (Rust core)
- **Signal protocol engine**: X3DH sessions (initiator + receiver), the
  Double Ratchet with skipped-key catch-up and out-of-order delivery,
  SenderKey sessions for groups, libsignal-exact wire formats
  (0x33 version byte, 8-byte HMAC trailer, WhisperText/WhisperRatchet/
  WhisperMessageKeys/WhisperGroup KDF labels, random padding to 16).
- **Inbound pipeline**: `enc` nodes (msg / pkmsg / skmsg) decrypt into
  WhatsApp protobuf messages; texts, replies, media, stickers, contacts,
  locations, reactions, calls and statuses are stored and surfaced live.
- **History sync**: on first link the account's chat list and messages
  arrive as encrypted blobs from the WhatsApp CDN — downloaded,
  HMAC-checked, AES-CBC-decrypted, inflated and parsed into the local
  store with progress events. Your chats land without touching your
  main phone.
- **Outbound**: sending text, quoted replies (extendedTextMessage +
  contextInfo), delete-for-everyone (protocol revoke), message edits and
  reactions — all encrypted per-recipient with sessions built from
  fetched prekey bundles (signature-verified).
- **Receipts**: delivery receipts always; read receipts honor the
  hide-read-receipts privacy switch; statuses are receipt-silent
  (incognito status viewing) until you choose otherwise.
- **Media**: images, videos, audio, documents and stickers download from
  the WhatsApp media CDN with the per-class HKDF key scheme and land in
  app-private storage, wired to the gallery.
- Prekeys upload now persists one-time key privates — inbound prekey
  messages decrypt across restarts (before, a reboot killed every
  pkmsg).
- Presence "available" is sent once the session opens.

### New — privacy (the matrix, for real)
- Hidden Chat Vault with PIN / pattern + device-credential unlock; hidden
  chats never open (and never notify) until the vault lets them.
- App lock (device screen-lock on every entry), screenshot protection on
  sensitive screens (FLAG_SECURE), hidden notification previews.
- Per-contact privacy overrides (hide read / block calls / ghost seen),
  blocked-number call filtering, unknown-number call filter.
- Do Not Disturb with a daily window, scheduled privacy profiles that
  flip no-blue-ticks + ghost + DND on a schedule, focus sessions.
- Privacy activity dashboard, session monitor (live connection state),
  device permissions manager.
- The feature store is AES-256-GCM encrypted under a hardware keystore
  key (local encryption at rest).

### New — messaging & media
- Chat search across synced history, conversation filters (unread /
  favorites / groups), pin / archive / mute / favorite actions on the
  core store, message reminders, conversation notes, contact labels,
  draft sync, JSON conversation export with the system share sheet.
- Unified media gallery, storage analyser, duplicate detection with
  one-tap cleanup, media collections.
- Automation: visual workflow builder (trigger → condition → action:
  notify / log / autoReply), templates, execution logs, failure
  tracking, recurring scheduled triggers.

### UI
- The bottom tab bar is now one liquid-material element — real blur and
  refraction in glass mode, theme-tinted so it is never a black slab on
  paper (or a white slab on ink); system navigation strips are
  transparent end to end.
- Delivery indicators: single tick (sent), double gray (delivered), blue
  double (read); edited markers and reactions render inline.
- OTA channel moved to **exwa.pages.dev** (the site is rebuilt, live and
  production-grade).

### Naming (new policy)
Major releases carry a name — 0.2.0 is **Astral**. Patch releases are
plain numbers and get no name. Release notes from now on explain the
fixes and the new features, like this one.

## 0.1.6.2 — the two-identity survival patch (patch)

**No new features. The app now survives anything the phone can do to it.**

Why every version died the same way even after the 0.1.6.1 fix: the
WhatsApp core is native code, and a native signal death (a wedged GPU
stack running the glass shaders, or the core itself hitting a sick
storage/socket state) never reaches any Java exception handler — the
process simply dies, the dialog loops forever, and neither crash logs nor
safe mode can ever see it. This patch removes that class entirely.

- Fixed: the engine now runs in its own process. A crash inside the
  WhatsApp core — no matter how violent — can only ever take down the
  invisible engine process; the app you see keeps running, shows an honest
  "Starting engine" status, and nudges the engine back to life. "exwa
  keeps stopping" cannot happen from the core anymore, on any version of
  anything.
- Fixed: the UI process no longer touches the native library at all. All
  pairing/status traffic goes through the local socket; the engine
  publishes its port through a handshake file both processes can see.
- Fixed: the graphics library (Orubus UI v0.1.3) degrades instead of
  dying — the first AGSL shader failure flips the engine into the classic
  drawn-frost tier for every panel, forever, rather than crashing frames.
- New: recovery mode gained "Continue without glass (Material look)" —
  one tap restarts exwa with the entire graphics engine switched off, for
  devices whose GPU stack needs time to heal. Everything else works the
  same; switch back in You → Appearance.
- New: the crash net now detects unclean process deaths (the native-signal
  class that used to be invisible) via a heartbeat file, and counts them
  into safe mode like ordinary crashes — and reports them in the copyable
  diagnostic.
- New: two identities ship with this release. `exwa` keeps the original
  package `app.orubus.exwa` (in-place update, OTA). `exwa2` installs as
  `app.orubus.whatsapp` — a completely fresh package identity for devices
  whose per-package state went sick: no shared storage, no shared
  permissions, no shared battery rules, nothing. Same code, same fix, new
  name on the launcher.
- Hardened: the native core now links with a 16KB max page size, so it
  loads on 16KB-page kernels as well as classic 4KB ones (a device class
  where `dlopen` used to fail before the app could even start).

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
