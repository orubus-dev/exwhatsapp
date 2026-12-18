# exwa Lab · Prism 0.2.9

Local Android preview · version code 30 · package `app.orubus.exwa.debug`

## Link and delivery

Keep **exwa Lab** installed. Updates must use the same application ID and signing key. Never uninstall, clear storage or revoke the linked device as part of an update. Android keeps regular **exwa** separate. Neither app can restore the other's session. WhatsApp can revoke a link independently.

An early relay handoff left Lab without a valid signed companion identity. That session could sign in and receive some traffic, yet a new encrypted conversation could fail after the server had accepted a send. The old local relay override also pointed at a workstation that was offline. Aurora 0.2.7.1 stopped using that override, checked the companion signatures and required same-account credentials and message keys. The repair replaces old key state in a database transaction and preserves existing chats. Earlier unconfirmed messages are never automatically resent by the repair.

The public relay holds the pairing connection while you switch apps. During pairing it temporarily receives the companion session and readable history. The app takes over after import. An unclaimed handoff is intended to expire 30 minutes after sync. Keep the pairing code private. Lab marks copied codes sensitive, protects the linking screen and omits codes from link notifications.

One check means server acceptance. Delivery and read receipts are separate events. If a send is unconfirmed, check with the recipient before retrying. Android background restrictions, connectivity, account revocation and missing keys can still interrupt live sync.

## Feature guide

| Area | Where to find it and what it does |
| --- | --- |
| Chats | Swipe to reply. Long-press for reactions, reply, local pinning, collections or more tools. Edit, react and delete for everyone require server acknowledgment. Direct and group sending use separate encrypted device copies. |
| Identity | Contacts permission enables saved names and pictures. Where available, the header and group sender labels use verified numbers and profile names. Tap a name to set a local alias, About, photo, description or wallpaper. Unknown private IDs stay unassigned until explicitly matched. A local match cannot authorize a call. |
| Privacy Hub | Ghost mode combines read, played, typing, recording, presence and status-view controls for this companion. Individual switches are available. Tap a conversation name for private reads. Other devices can report their own activity. |
| Deleted items | Anti-delete retains eligible incoming text that already arrived. Text updates can remain visible until their original 24-hour expiry. Earlier missing content cannot be recovered. View-once items stay concealed. |
| Locks | Device authentication protects app access and individual hidden or locked conversations. Use a biometric where available or the Android device PIN, pattern or password. Screenshot protection is available for sensitive screens. Locked chats are excluded from general search and batch export. |
| Notifications | Choose media and text previews, notification icon, alert sound through an Android channel, group mute, individual member mute, optional status alerts and call alerts. Android settings still control delivery and sound. |
| Message tools | Select and copy a substring, export individual text, select multiple texts for Android sharing, edit the local display, and undo local deletion within 5.5 seconds. Use local pins, collections, group bookmarks, folders and search. Libraries show up to 250 matching records. |
| Appearance | Settings → Customize exwa has five local themes, three launcher icons, reaction palettes, switches with adjustable motion, serif and compact styles, rounded bubbles, tab visibility, navigation labels, an AI shortcut and immersive mode. A launcher may move its shortcut when an icon changes. |
| Voice | Review and send Opus recordings. Long-press a voice note → More tools for audio export, WAV conversion or offline English transcription. Recognition handles supported notes up to five minutes and can make mistakes. The model first expands into app-private storage. |
| Media | Chat → More → Media shows the conversation gallery. Fetch supported attachments when the local file is missing. Authenticated downloads are limited to 12 MB. Batch export creates an unencrypted ZIP in a destination you choose. Stop cancels remaining work and can leave a partial ZIP. |
| Video | Playback speed and picture in picture are available where supported. Private chats and status clips disable picture in picture. Media studio offers 480p and 720p MP4 encoding. Android 10's software fallback supports short SDR videos up to 90 seconds with AAC or no audio. Output is limited to 512 MB and may exceed the original size. |
| Media studio | Convert JPEG or PNG, adjust JPEG quality, enlarge images, combine two to four photos into a vertical collage, or hand an original file to WhatsApp as a document. Select one photo and audio for a square sound clip of up to eight seconds. It plays as an MP4. |
| Updates | Display active updates chronologically, play supported media, save available status text and media, save a text draft and split longer captions. Choose a photo or video to pass to WhatsApp. Each post requires audience selection and confirmation in WhatsApp. A calendar reminder can prompt you to post. |
| Calls | The Calls tab and direct chat headers can start voice or video calls through a single verified WhatsApp contact entry. Lab displays an incoming card when a call alert is active. Silence selected contacts, unknown callers, voice or video alerts in Lab. Opening WhatsApp lets you answer or decline. |
| Groups | Open the group menu → New poll. Review the draft and send it manually. Members quote that message and reply with one number. Long-press the poll → Vote and results. Counts use the latest valid, visible reply per known sender in that group. Votes are public and local history gaps or unresolved alternate identities can affect counts. |
| Orubus AI | Review prompts before asking for translation, a reply, a summary of up to 80 recent messages within the prompt limit or reminder extraction. AI settings explain privacy, terms, community guidelines and model errors. Prompts may be retained remotely. Voice transcription runs locally. |
| Automation | Customize quick replies, use suggested responses and question filtering, or set calendar and group event reminders. Workflows can log or notify. Business replies and AI access default on for fresh settings. No automatic reply happens until you save a keyword and template for a chat or group. Exact recent matches are limited to one response per chat per ten minutes. Optional AI rewriting sends the saved template. Ghost mode, private reads and some notification restrictions pause these rules. |

## Scope still open

- Native WhatsApp call transport, recording, call rejection and blocking across other clients are unavailable. Lab controls its own alerts.
- No account-wide last-seen freeze, suppression of mandatory delivery confirmations, recovery of unavailable media, view-once saving or forwarding-attribution removal.
- The poll tool uses normal quoted messages. Native WhatsApp poll creation, encrypted native vote management and voting in existing native polls remain open.
- Status publishing still requires confirmation. No autonomous scheduler, stored WhatsApp audience presets, unmarked reshares or server upload-limit overrides. WhatsApp controls final video quality and length.
- No online theme marketplace, arbitrary font packs, custom system emoji renderer, AI sticker generation or native audio stickers. The media queue is foreground-only. No unrestricted background video service.
- Orubus guest chat is integrated for reviewed prompts and template rewriting. It does not continuously read the entire inbox. The automatic categories and workflow actions are limited to the rules described above. Some tools share a master setting.

## Verification

- A same-account repair and subsequent in-place upgrades preserved the link in device testing. Successful import and live synchronization do not guarantee that all historical messages are available.
- 49 offline Rust tests passed. One opt-in live test was skipped. Both Android debug flavors and the instrumentation APK compiled. The emulator passed 19 checks including media authentication, Opus playback, WAV, offline speech on silence, ZIP isolation, H.264 conversion, audio plus video export, poll isolation, history, contacts, group labels, notifications, privacy, call matching, chat tools, automation and IPC.
- Synthetic UI checks covered chat names and numbers, message pins, Ghost mode, settings, changing the launcher icon and selecting a theme. These use fictional data. No live group messages, calls, AI replies, destructive message actions or status posts were initiated for these tests.
- The Android 10 emulator exercised the software video fallback. Hardware encoding on the Samsung, transcription accuracy in real conversations, live group delivery, long idle periods, all carriers and all media codecs remain unverified. This preview has no guarantee of flawless behavior.

## Build and provenance

Use the README build instructions with JDK 17, Android SDK 35 and the Rust Android targets. Build the Rust libraries before Gradle. Source archives omit signing keys, generated native binaries, local sessions and chat contents. Use a private, consistent signing key for your own installations. This local debug APK has debugging enabled. This page documents the earlier Prism preview. See [Eclipse](ECLIPSE.md) for current features.

Offline speech uses [Vosk](https://alphacephei.com/vosk/models), model `vosk-model-small-en-us-0.15`, copyright 2020 Alpha Cephei Inc, distributed under Apache 2.0. The original model archive and license are bundled in the Android assets. Model SHA-256 is `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`. Video conversion and playback use Android Media3.
