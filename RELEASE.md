## 1.2.1 — Phaseless (major)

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

