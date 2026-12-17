# 0.2.5.2 — Undertow patch (the pairing spinner + channel deaths)

**The spinner died before the answer did.** This patch makes code generation
one continuous, unclickable, self-healing effort — and gives every failure an
honest name.

## What broke

Tapping "Get linking code" started the spinner, but the poll loop cleared it
the moment the relay said `issuing` — before any code existed. The screen
then sat silent: no code, no error, no spinner. Users tapped again (the
button had re-enabled itself), and every tap opened a fresh channel and
fired another requestPairingCode at WhatsApp. A few taps later the account
hit rate-overlimit, the channel finally reported `failed`, and the app
printed a bare "Try again" under "Channel closed" — minutes after the
spinner had died. Sometimes the relay itself hammered WhatsApp: a
requestPairingCode that resolved empty fell through its retry loop with no
delay, six rapid-fire IQs into the rate limiter. The engine's ping loop
stomped the status line every 1.5 s, and a hung engine socket froze the
whole pill indefinitely.

## Fixed

- **The spinner rule.** The button spins from the tap until a code is on
  screen or a real error lands — the two always land together, and a
  spinning button cannot be re-clicked. A waiting channel can no longer be
  rate-limited by its own user. The rule holds across relaunches (a
  restored channel without a code keeps the CTA busy while checked) and on
  the website.
- **Silent self-healing.** Transient channel deaths (dropped connections,
  codes that never issued, evicted channels) reopen themselves —
  depth-bounded, spinner still running — instead of surfacing as errors.
  Rate limits, unregistered numbers and logged-out devices stay terminal.
- **Honest copy everywhere.** Every failure class says what happened and
  what to do; OkHttp's raw "Failed to connect to…" never reaches the screen
  (transport starts are retried twice first).
- **Status pill ownership.** The relay's pairing status owns the pill while
  an effort is in flight; the ping loop only fills quiet moments; pings are
  bounded by a 4-second timeout so a stuck engine can never freeze the UI.
- **Relay hygiene.** Every pairing retry path waits its turn (no more
  zero-delay hammering), dead sockets are re-established between attempts,
  two bounded extra rounds follow a stalled issuing, and mid-pairing drops
  get six reconnects instead of four.
- **Website parity.** exwa.pages.dev/link retries failed opens and shows
  "Start a new link" on the code card when a channel dies — no more
  stranded pages.

Same linking architecture: the channel lives on the relay, the session is
claimed once through the handoff code, and the app does all the talking
after the claim. No new permissions, no protocol changes.
