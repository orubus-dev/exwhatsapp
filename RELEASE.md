# 0.2.5.3 — One WhatsApp channel per phone (the registry fix)

**The system bug is gone.** Every "get linking code" — a tap, a retry, the
app and the website at once — now shares ONE live WhatsApp channel per
number. The account can no longer be rate-limited by the app itself.

## What broke

Every POST /pair/start minted a fresh session id, a fresh pairing object on
the relay, a fresh WhatsApp socket with fresh credentials — and fired a fresh
requestPairingCode IQ at WhatsApp. Re-taps, transport retries, silent
reopens, and the app racing the website all opened **parallel pairing
channels for the same number**. That is what faltered: codes that worked on
one channel while another was being opened, "try again" / "failed to
connect" that came and went, and the account drifting into rate-overlimit
after a few taps. An earlier fix throttled the retries *inside one channel*;
nothing stopped the system from opening several channels at once.

## What changed

- **One channel per phone.** A session registry on the relay now owns the
  phone→channel map. While a session lives, every start returns the SAME
  sid, pin and code — no matter how many times it is called, from the app
  or the site, in parallel or in sequence. Session creation happens inside
  the registry, serialized; an in-flight start is trusted rather than
  probed (a state probe can outrun the start across two objects and
  wrongly open a second channel).
- **Rate-limit cooldown.** If WhatsApp rate-limits a number, the registry
  holds it for 90 s: any new "get linking code" in that window gets the
  honest countdown message with **zero** new pairing requests.
- **Fail fast on refused numbers.** `bad-request` (number not on WhatsApp)
  now ends the attempt immediately with "That number is not on WhatsApp"
  instead of burning eight more requests against a hard no.
- **Honest code lifetime.** The reuse window for an on-screen code now
  matches WhatsApp's real code lifetime (45 s → 90 s): a re-tap past the
  old grace burned a fresh IQ for nothing.
- **History download progress bar.** The user-visible request: while the
  relay holds the channel and pulls the message history, a progress bar
  sits at the top of the pairing screen — indeterminate while the channel
  warms up or the claim imports, a real 0-100 percentage once WhatsApp
  reports progress.
- **Claim/cancel free the slot.** A claimed or canceled session releases
  its registry entry so the next link for that number starts clean.

## Architecture, stated plainly

The **server** (exwa-relay on Cloudflare, Baileys 7.2.3 — the same shape as
botexcalibur) generates the pairing code and holds the WhatsApp channel
open while the user types the code into their phone. The server then keeps
that channel until the message history (chats, contacts, messages) has
finished streaming, and hands credentials **plus** the captured history to
the app in one claim. The Rust core never generates pairing codes; it
adopts the finished session and takes over the device slot. This has not
changed — what changed is that the system can no longer open a second
channel behind your back.

versionCode 18 — exwa 0.2.5.3 (13,8xx,xxx B).
