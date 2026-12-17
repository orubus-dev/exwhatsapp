# 0.2.1 — Phaseless Sky (major)

**The link lives in the sky, not in your phone's RAM. Phaseless Sky is the
release where linking stops being a fight with Android: the WhatsApp pairing
channel is held open by the relay on exwa.pages.dev, the code can't go stale
while you paste it, and the finished session is handed to the app the moment
WhatsApp accepts the link.**

The symptom was exact: you tap "Get linking code", the code shows, you leave
the app to type it into WhatsApp — and the phone answers "Couldn't link
device: something went wrong" or "check the phone number or get a new code".
The cause was physics, not code: the companion handshake ran inside the app,
and the moment the user left it, Android froze the engine mid-handshake and
the edge dropped the channel. A wake lock and auto re-issue only moved the
cliff. Phaseless Sky removes the cliff: the channel now lives on the server.

### Fixed
- **Linking works when you leave the app.** The pairing channel is a real
  WhatsApp companion connection held open by the exwa-relay on Cloudflare
  (one Durable Object per session, Baileys-class protocol stack). The app
  asks the relay for the code, shows it, and polls; you can close the app,
  lock the phone, or switch networks — the channel is alive on the server
  until WhatsApp accepts.
- **The "wrong code" class of errors is gone.** Codes are issued server-side
  against the same connection that completes the handshake, so the code the
  phone checks is always the code a live channel expects.
- **The site is where it should be.** Everything deploys to
  **exwa.pages.dev** — the misspelled `exwas.pages.dev` deploy job is gone;
  the product site, the OTA manifest and the pairing endpoints all live on
  the correct URL.
- **The battery-exemption gate is gone.** "Turn on work in background" before
  linking existed only to keep the on-device handshake alive — the relay
  makes it pointless, so the blur gate was removed from the login flow.
- **The icon is the real one.** The green EX chat-bubble brand mark (the one
  on the pairing screen) replaces the placeholder across the website, the
  manifest, the OG/Twitter cards and the README.

### New
- **exwa.pages.dev is an endpoint, not only a download page.** `/api/pair/start`
  opens a channel for your number, `/api/pair/state` mirrors it, and
  `/api/pair/claim` hands the finished session over exactly once, guarded by
  a 6-digit pin. The `/link` page runs the full flow from any browser.
- **Session handoff into the app.** When WhatsApp accepts, the relay exports
  the key set in exwa's native credential format (noise/identity/prekey hex),
  wipes its copy, and the app adopts it via `pair.import_creds` — the engine
  reconnects on the adopted keys and your chats land. The app can be killed
  at any moment; relaunching resumes the poll and claims automatically.
- **Web-first linking.** Start on the site (any browser, even a PC), get the
  code, link, then paste the `sid.pin` handoff shown on the page into the
  app — same one-time claim path, same result.
- **Live channel telemetry stays.** `/api/link/state` keeps mirroring pairing
  phases (code · linked · failed) — phase only, never codes, never keys.
