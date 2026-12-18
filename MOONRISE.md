# Moonrise · v0.2.6.5 review

Historical instructions for Moonrise only. For current Lab builds see PRISM.md. The old workstation override is ignored.

This is a review build. The app checks the secure v2 route without sending your number. It retries the check if the relay is unavailable. The debug app can also use a temporary local test relay. Neither path requires a GitHub token in the app.

## Testing the messaging patch

The core now requests offline batches on reconnect until the queue ends. A real device test reached the end marker and stored messages. Some earlier handoffs lack the companion signature and some messages lack matching encryption keys. Existing history stays in its original installation. For a fresh test, keep the original debug app and link the production-signed app separately. Never share a pairing code or credentials.

- Android 10 and newer can record Opus voice notes in direct chats and groups. Tap the microphone, stop, review, then send or discard. Audio downloads use a separate authentication key from stickers.
- Swipe right or hold a message to reply. The composer waits for server acknowledgment. Delivery requires a separate receipt. A timeout can be ambiguous, so check the thread before resending.
- Android contact permission enables local matching. Where available, direct chats show the number together with a saved or profile name. Group labels use known sender numbers, including explicit mappings returned for participating groups. The service does not upload the Android address book. It asks WhatsApp to resolve the phone identifiers already supplied in the linked account's contact and chat history, retaining explicit pairs for existing chat or sender IDs. Private IDs without shared numbers cannot be converted. Tap a direct chat title to confirm a local match. This does not change the recipient.
- Allow Android notifications for message and incoming call alerts. Settings offers optional status alerts, initially off. Call alerts open the official WhatsApp app if available. Muting, hidden previews, the vault and focus settings affect alerts.
- Anti-delete keeps incoming ordinary text received before a sender revoke when enabled. View-once content, outgoing revokes and local deletions are excluded. Earlier missing content cannot be restored.
- Live traffic relies on a linked companion session and the Android background service. Disconnection, network restrictions, unavailable keys and OS process limits can delay or prevent updates. New handoffs include the signed companion identity. Some older links lack that identity. Verify delivery on a consenting test account before relying on this preview. Live multi-device delivery is unverified. Group text, replies and voice use a fresh group roster and device list. The engine waits for server acknowledgment. Incomplete device or key lookup fails the send. Offline tests verified a quoted message on two simulated devices. No live group message was sent. Large groups may exceed the timeout. Direct sends wrap a separate copy for each of your other devices and encrypt a separate packet for each recipient device. A four-device offline test exercises both formats. Retry receipts for failed incoming decryption are capped at three per sender and message. No automatic resend of old outgoing messages.

## What changed

The old handoff read Durable Object storage as if its list result had an array of keys. It actually returns a Map. History and one-time prekeys could disappear during export. The relay now iterates the Map, validates batch continuity, waits for queued writes, and reserves the handoff before closing the socket. A second caller entering the same number receives no code, session ID or PIN. An alarm leaves a healthy waiting socket alone.

Baileys holds the connection while the user switches apps. After linking it collects history and new messages while the phone is away. It waits about 22 seconds after a batch or 45 seconds without any history, with a five-minute ceiling. The unclaimed link expires after 30 minutes. Android claims once and passes the payload to the Rust engine for local SQLite import and direct reconnection. The server does not remain a second permanent client.

The dock groups Chats, Updates, Communities and Calls. The separate sparkle opens Orubus AI. The settings icon opens preferences, including wallpaper and AI options. Long-press a message to review an excerpt before sending anything to the guest AI service. AI access defaults off. The service may retain submitted text. The in-app guidance needs product and privacy review before release.

## Using the history patch

Install the signed debug update in place over the matching Moonrise debug build. Keep the existing link. Opening **All** includes archived conversations with messages. **No history** keeps metadata-only chats accessible. Scroll up for earlier messages. Settings shows counts from the local store, which can differ from the number of import writes when IDs repeat. Counts cannot establish what the primary device withheld.

Choose **Use saved contact names** in Settings to opt into matching numbers locally. Tap the conversation title to assign a local label. The relay now retains explicit phone mappings on new transfers. Existing private IDs without those mappings remain private. Expired media may remain unavailable. The sticker loader verifies downloaded ciphertext and uses a bounded private cache. It skips deleted and view-once records identified by the core.

The Android instrumentation runner exercises synthetic history, pagination, private IDs, WebP decoding, invalid authentication tags and excluded records. Run it on an emulator with the app and test APK installed.

```sh
adb shell am instrument -w app.orubus.exwa.debug.test/app.orubus.exwa.HistoryChecks
```

## Test locally without publishing

Use an isolated test account and a trusted workstation. The debug installation has the package name `app.orubus.exwa.debug`. Select the intended phone with `ANDROID_SERIAL` and check `adb devices -l`. The launcher restarts only this debug package. Keep the phone and Mac connected throughout pairing and import.

1. Build the Rust libraries and APK using the README. Install the exwa debug APK.
2. In a separate, clean copy of the relay directory, use Node 24, npm, OpenSSL and Android platform tools. Skip the Worker-only dependency patches for this local run.

```sh
npm ci --ignore-scripts --omit=dev
npm test
node scripts/local-relay.mjs
```

3. Wait for **Mac relay connected** on the phone. Enter your own number and generate one code. Switch to WhatsApp, open Linked devices, choose Link a device and select the phone number option. Enter the code privately. Return to exwa.
4. Check the import count. Compare several known conversations and recent timestamps with the primary phone. Verify messages arrive after the relay closes and the app restarts. Test sending only with a consenting recipient. Check the linked devices list and remove the test device when done.
5. A local relay listens only on loopback through adb reverse. It uses a per-run TLS certificate and random client ticket. Session data lives in memory on the workstation. The process stops after the first successful transfer or two hours. To repeat the test, run the script again. To restore the public endpoint, remove only the local debug configuration and restart the app.

```sh
adb shell run-as app.orubus.exwa.debug rm -f no_backup/moonrise.json
adb shell am force-stop app.orubus.exwa.debug
```

## Connection recovery

A code expires if its socket drops before acceptance. A delayed reconnect leaves a healthy socket alone. When WhatsApp accepts a link and requests a restart (515), the relay reuses the accepted identity. The development runner prints only predefined pairing stages and numeric error categories. On the Android 16 test device, a fresh attempt reached acceptance, resumed after the restart, imported real history and established a direct connection after handoff. No personal data or account counts are included in these notes. The production Worker still needs separate validation.

## Verification and limits

- The 24 Node tests exercise production handoff code with simulated storage, socket and protobuf boundaries. The Android unit-test task currently has no sources. Run the Rust suite separately with `cargo test --locked` in core.
- Both debug flavors compiled with Gradle 8.11.1, JDK 17 and SDK 35. All three native libraries were rebuilt with NDK r27c. The Rust suite passed 43 offline tests. The opt-in live pairing test was skipped. Run the independent encrypted exchange after building the Rust example with `cargo build --locked --example interop_fixture` in core and installing relay dependencies. Run `node scripts/test-interop.mjs` in relay.
- An offline emulator imported eight synthetic chats and nine messages including a text status through the native engine. A separate offline UI build exercised navigation, filtering, status viewing, AI review and settings on Android 16. These checks do not establish live history completeness.
- The single transfer is bounded to 10 MiB of history with a 256 KiB per-record limit. Oversized or unencodable records trigger a partial warning. WhatsApp may provide fewer records. Socket loss, object eviction or a lost one-time response may require relinking.
- The relay temporarily sees the account session and readable messages. The registry may retain a phone mapping after timeout until the next attempt. A random per-run credential protects the local engine socket. Local history is not isolated by account. Before broader testing, separate account stores and review cleanup and retention. Avoid switching accounts within one installation.
- Text status drafts use WhatsApp for final publication. Calls shows records, Communities lists groups, and AI suggestions require review. Direct media status publishing, a full calling stack and unattended AI management are outside this preview.

## Deployment order after review

Validate the Worker in staging with its real Durable Objects, then release the Worker, Pages proxy and pairing page before the Android build. Check POST requests under `/api/pair/v2/` and the one-time claim on a test device. The legacy API remains available for older clients. A named vX.X or vX.X.X release is a major milestone. Reserve a fourth component for fixes. No tag or OTA manifest change is included.
