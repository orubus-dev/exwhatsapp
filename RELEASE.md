# 0.2.5.4 — The relay stops shooting itself (bad-request at the root)

**Answering the question directly: the server maintains the connection and
Baileys — on the server — generates the code.** The app never generates it;
the Rust core never generates it (its legacy `pair.request` path is unused).
That division is correct and unchanged. What was broken is *how* the server
asked WhatsApp for the code.

## What broke (read from the relay's own event logs)

The live relay's Durable Object event log showed the truth for a real
Nigerian number:

```
start            pairing requested for +2348092773002
qr_stage         WhatsApp QR stage observed; requesting phone pairing code
pair_code_error  bad-request            ← 300ms after QR, mid-handshake
failed           That number is not registered on WhatsApp
pair_code_request  (2s later — a re-armed timer, no terminal guard)
pair_code_error  rate-overlimit         ← the account is now rate-limited
```

Three system bugs, one root:

1. **The pairing IQ fired while the channel was still `connecting`.** The
   very first `requestPairingCode` went out ~300ms after the QR stage —
   before WhatsApp finished provisioning the companion device. WhatsApp
   answers an IQ from an unprovisioned device with `bad-request`, and the UI
   printed **"That number is not registered on WhatsApp" for a perfectly
   real number**. The reference implementation (botexcalibur.pages.dev)
   pauses at this exact stage — that is why it works and exwa didn't.

2. **A failed channel re-armed itself.** `issuePairingCode` had no
   terminal-phase guard: the 3-second socket timer, the QR hook and the
   close-path reconnect all called back into it after a `failed`, stacking
   pairing IQ after pairing IQ onto the same credentials until WhatsApp
   answered `rate-overlimit`. The relay was the hammer.

3. **Every panicked re-tap minted fresh credentials.** A refused number fell
   straight through the registry into a brand-new session — new sid, new
   WhatsApp socket, new identity — and another IQ. The credentials churn,
   not the taps themselves, is what locked the account out.

And two app-side bugs that made it look insane:

4. **The number was assembled raw.** Typing the local trunk zero
   (`0809…`) produced `23408092773002` — genuinely not on WhatsApp; pasting
   a full international number glued the dial code on twice. Both read back
   as "that number is not on WhatsApp" for a real one.

5. **"Reaching WhatsApp" was a false alarm.** The engine's `connected` flag
   is *always* false for an unregistered engine — that is normal while the
   server holds the channel — but the status pill printed "Reaching
   WhatsApp" for it forever, flip-flopping against "Opening the channel…",
   and sat frozen on "Opening the channel…" for a full minute when WhatsApp
   was simply slow.

## What changed

- **The relay waits for the channel to be genuinely `open`** (bounded 20s)
  before the first pairing IQ — the botexcalibur behavior. `bad-request` can
  now only mean the number itself.
- **Terminal phases are terminal.** A failed/expired/canceled/synced channel
  can never re-arm: not from the timer, not from the QR hook, not from the
  close-path reconnect, not from a re-start.
- **A hard per-channel IQ budget (4)** with 8s minimum spacing between real
  requests — one channel physically cannot hammer.
- **Refused numbers cool down in the registry (45s)** — same sid, same
  error, zero new WhatsApp traffic — instead of minting fresh credentials
  per tap. Rate-limited numbers keep their 90s cooldown.
- **The browser fingerprint matches the proven reference**
  (`ubuntu('Chrome')`, the exact setup botexcalibur links with on the same
  Workers runtime).
- **The number is assembled in exactly one place** in the app: `00` prefixes
  stripped, pasted international numbers never double-glued, trunk zeros
  dropped, impossible lengths refused locally without burning an IQ. The
  /link page on exwa.pages.dev got the same hygiene.
- **The status pill is honest.** A live relay effort owns it end to end; the
  false "Reaching WhatsApp" is gone (unregistered engine now reads "Ready —
  get your code" in the quiet moments); an opening that outlives 20s says
  "Still opening the channel — WhatsApp is slow right now (Ns)…".

## Files

- `relay/src/pair-do.js` — open-gate, terminal guards, IQ budget, fingerprint
- `relay/src/registry-do.js` — refused-number cooldown
- `app/.../ui/screens/PairScreen.kt` — number normalization, honest pill
- `site/link.html` — same number hygiene
