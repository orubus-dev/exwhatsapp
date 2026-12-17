# 0.2.4 — Confluence (major)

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
  WhatsApp's class names ("WhatsApp Image Keys", "WhatsApp History Keys" —
  not the wire ids), and the 10-byte MAC covers iv‖ciphertext (no IV prefix
  in the file layout, no 16-byte skip). Photos, videos, voice notes,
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

Built from both merge branches (claude/ios-replica-sync-glass +
vibe/glass-fixes-and-message-sync — identical trees, reviewed and merged).
Core tests: 27/27 green. versionCode 14.
