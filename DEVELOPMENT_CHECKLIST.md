# EXWA 0.3.26 · Lucent development checklist

The numbers map to the comprehensive brief and its Status addendum. Testing means a feature has an implementation with acceptance checks outstanding. Verified applies only to the exact check recorded. A passing build does not certify a provider connection.

## P0

### 1. Development workflow · Implemented

**Modules**  DEVELOPMENT_CHECKLIST.md

Maintain release evidence, dependencies, and pending acceptance checks here.

### 4. Application refresh and crash management · Testing

**Modules**  CrashNet, RecoveryScreen, ExEngineService

- [x] Samsung fixture checks passed for `safeRefresh`.

Replaced destructive reset with refresh, reconnect, diagnostic export, nested crash causes and recovery guard. Verify recovery after a real service crash.

- [ ] Preserve accounts and messages during refresh. Check restart, crash loop recovery, nested traces, copy and export.

### 8. Voice and video calls · In progress

**Modules**  DirectCallHost, DirectPeer, CallWire

- [x] Samsung fixture checks passed for `callMatching`.

Emulator tests use a silent audio source. Physical device tests disable capture and check negotiation, synthetic video and call notifications separately. Audio focus, communication routing and an interruption guard protect capture. Still requires a real two-account test, Bluetooth and network handoff, background service support, and reproduction of the reported crash. Ordinary WhatsApp interoperability remains blocked.

- [ ] Exercise incoming and outgoing voice and video, answer, decline, cancel, timestamps, mute, camera flip, speaker, Bluetooth, missed calls, history, reconnect, permission denial and foreground transitions.

### 12. View-once media · Testing

**Modules**  ProtectedPhoto, pipeline

- [x] Samsung fixture checks passed for `protectedDecode`, `protectedSenderAliases`, `viewOnceStaging`.

V1, V2 and extension envelopes, bounded upright image decoding on Android 9+, secure in-memory video and retry before ticket redemption. Test real sender delivery and orientation. Expired, consumed and missing tickets cannot be replayed.

- [ ] Open one fresh photo and one fresh video from a test sender once, retry an interrupted download, close and verify that no shared copy exists. Retained ordinary media follows its separate rules.

### 24. Engineering standards and testing · Testing

**Modules**  HistoryChecks, core tests

Build isolated fixture APKs with -PisolatedChecks. Verify that their package suffix is .checks64 before running HistoryChecks. Remaining live and multi-device checks listed above.

- [ ] Exercise offline, reconnect, rotation, large fonts, security and privacy, light and dark mode, memory usage and real device behavior.

### 25. Implementation priority · Implemented

**Modules**  Release gates

Protect identity and retained data, test the transport before making interoperability claims, and separate provider limits from UI work.

### 26. GitHub and final delivery · Testing

**Modules**  Gradle, Git, release workflow

See the build record below. Verify remote SHA after push. The Lab update and the production signing workflow are separate deliveries.

- [ ] Review changes, build, lint, run automated and manual checks, document limitations, commit and verify the pushed branch.

### 27. Device export root · Testing

**Modules**  MediaDirs, MainActivity

- [x] Samsung fixture checks passed for `deviceFolder`, `deviceExports`, `permanentCopy`.

Prepare Downloads/EXWA on first foreground launch and again on return on Android 10+. Save explicitly into type subfolders. Android 8–9 uses the system picker. Confirm no partial exports or duplicate overwrites.

## P1

### 2. Status system improvements · Testing

**Modules**  UpdatesScreen, StoryPage, StatusActivityPage, session/action

- [x] Samsung fixture checks passed for `statusActivity`, `statusReplyPreview`, `statusReplyLayout`, `statusQueue`, `statusRetryIsolation`, `viewedGroups`, `storyPosition`.

Expandable text and media captions, separate view, like and reaction counts, reply previews, retained text actions. Test live receipt delivery, like removal and expiry with another client. No deleted media export.

- [ ] Activity by post with avatars, counts, names, timestamps, replies, reactions, and likes from protocol events. Check photo, text and video previews, expired replies, expandable text, and anchored Save, Forward, Select and Delete actions.

### 3. Message editing · Testing

**Modules**  Prefs, ChatScreen, ChatTools, FeatureScreens

- [x] Samsung fixture checks passed for `editedLabels`, `editHistory`.

Global and per-chat Edited labels with history kept independently. Verify live edits across devices. The label setting is local.

- [ ] Toggle the local Edited label globally and per chat. Check synchronization, original message IDs, history and replies.

### 5. Chat interface improvements · In progress

**Modules**  ChatScreen, VoiceNote, QuoteCard, MessageCard, session/group

- [x] Samsung fixture checks passed for `voiceReplies`, `messageCards`, `quoteCards`, `opusPlayback`, `offlineOrderAndRecovery`.

Voice reply recording, original sender, quoted media and timer metadata now travel with the queued Opus note. Added link, contact and location cards. Verify keyboard, slide cancellation, locked recording, preview, playback and the received bubble with a second client.

- [ ] Review button order and spacing with the send control last. Check all media types, quoted and forwarded content, waveforms, lock, pause, cancellation and audio previews.

### 6. Unread messages and scroll restoration · Testing

**Modules**  HistoryReader, ChatScreen, store, api

- [x] Samsung fixture checks passed for `unreadDivider`, `unreadSuffix`, `paging`.

Visible messages advance unread state. Restore per-chat reading anchor and offset over up to 25 pages. Test very old anchors, incoming messages during reading and font changes.

- [ ] Read 13 of 20 unread messages, leave and return at the same offset with seven unread. Check a new incoming message during reading.

### 7. Presence and real-time activity · In progress

**Modules**  ContactActivity, session

- [x] Samsung fixture checks passed for `presence`.

Direct online, last seen, typing and audio activity have local checks. Verify both directions against real sessions. Media send presence depends on transport support.

- [ ] Test both directions of online, typing, recording and last seen under privacy settings. Only show activity provided by the transport.

### 14. Notifications · Testing

**Modules**  MessageAlerts, NotificationEngine

- [x] Samsung fixture checks passed for `notificationActions`, `alertAuthors`, `groupedAlerts`, `lastNotificationSurvives`.

Resolve names and cached portraits, deduplicate, group and respect private previews. Verify real lock screen behavior on multiple Android versions.

- [ ] Check branded monochrome icon, sender and group portrait, previews, inline reply, grouping, deduplication, mute and routing to the correct account.

## P2

### 13. Application loading and performance optimization · Testing

**Modules**  MainActivity, HistoryReader, CallsScreen

- [x] Samsung fixture checks passed for `startup64`, `paging`.

Prioritize ten chats, load the remaining rows, use local call records and display skeletons. Large account timing and memory profiling remain.

- [ ] Measure time to first ten cached conversations, remaining background refresh, cache reuse, shimmer and memory on large lists.

### 15. Message forwarding · Testing

**Modules**  Audience, StickerShelf

- [x] Samsung fixture checks passed for `forwardSearchViewport`, `forwardTargetIdentity`.

Recipient search and confirmation, recent and group filtering. Verify partial failures and mixed batch forwarding.

- [ ] Filter contacts and recent chats, select multiple recipients and verify order, preview, confirmation and delivery of supported attachments.

### 16. New conversations and contact creation · In progress

**Modules**  ChatsScreen, ContactPicker

- [x] Samsung fixture checks passed for `contacts`, `transferredContactsAndStickers`.

Android contact insert with separate fields and country code. Registration lookup and new group/community flows remain.

- [ ] Test new chat, contact, group, community and channel creation. Check country codes, names, storage selection, authorized registration lookup and navigation.

## P3

### 11. Image, video and status editors · In progress

**Modules**  UploadStudio, UploadRender

- [x] Samsung fixture checks passed for `photoBrushes`, `editedPhoto`, `editedVideo`, `mirror`, `mediaEditBatch`.

Mirrored photo and video preview and rendering, redo and highlighter. Photo-only blur and mosaic brushes sample the upright crop. Verify rotated sources, export quality, long clips and additional tools.

- [ ] Check each entry point, crop, flip, rotation, trimming, timeline, mute, overlay positioning, brush weight, highlighter, pixelation, blur, undo, redo, text fonts, alignment and backgrounds. Compare preview with exported files.

### 17. Group mentions and profile interactions · In progress

**Modules**  ChatScreen, ChatTools

- [x] Samsung fixture checks passed for `groupMentions`, `groupLabels`, `avatarGraphemes`.

Group @ picker, outgoing roster check, incoming name formatting and links through existing privacy gates. Suggestions currently cover known group senders. New silent members and older messages without mention metadata require additional sync. Profile action parity remains.

- [ ] Verify group suggestions and member links. Review avatars, profile details, shared media, download, forward, sticker, call and message actions in every entry point.

### 18. Stickers · Testing

**Modules**  StickerTray, StickerShelf

- [x] Samsung fixture checks passed for `stickerEditor`, `stickerRemoval`, `stickerDuplicates`.

Saved sticker context menu, selection, favorite, forwarding and removal. Hash markers prevent automatic reimport. Pack removal stays separate. Full editor parity and synced-only batch selection remain.

- [ ] Check anchored edit, save, favorite, pack, select, forward and delete actions. Distinguish favorite removal from disk and pack removal.

## P4

### 9. Modern visual design system · In progress

**Modules**  LiquidSurfaces, ExwaGlassEngine, Theme

- [x] Samsung fixture checks passed for `themeContrast`, `mediaContrast`, `keyboardFadeBounds`.

The AGSL renderer now handles distinct window coordinates, menu geometry and glass surfaces in chat and call controls. Shared components cover 40 alerts, 14 dropdowns, six bottom sheets and the custom Orubus popup. Full-screen media and system windows keep their own semantics. Cross-device contrast, high font scales and GPU costs require further review.

- [ ] Test menus over moving backdrops with blur, refraction, highlights, motion and contrast. Verify Material mode, reduced capability fallback and small screens.

### 10. Appearance and fonts · Testing

**Modules**  Theme, YouScreen

- [x] Samsung fixture checks passed for `bundledFonts`.

14 bundled font families and independent message override. Check large type, emoji and fallback glyphs. Font licenses are packaged in assets/font_licenses.

- [ ] Check 10 or more licensed fonts, preview, independent message styling and persistence after restart.

## P5

### 19. Meta AI compatibility · Blocked

**Modules**  session, api

No verified supported Meta AI endpoint for this linked client. Requires an authorized integration and connection tests.

- [ ] Check explicit errors for unsupported Meta AI conversations. Requires an authorized endpoint and supported message types.

### 20. Orubus AI integration · Testing

**Modules**  OrubusScreen, DuckPage, OrubusPlugin, OrubusText

- [x] Samsung fixture checks passed for `duckOrigins`, `guestHistory`, `orubusText`, `assistantDropBounds`.

The voice button opens the microphone-gated Duck.ai site. No Android speech synthesis on this path. Check live two-way audio, Bluetooth, interruption and server availability. Existing text streaming, image creation, photo input, regeneration and opt-in encrypted history need live regression. Multiple threads, extended files and full Markdown remain open.

- [ ] Verify text streaming, code formatting, files, images, voice, retry, generation, response interruption, retained context and memory deletion on each account.

### 21. Orubus AI sandbox and extensibility · In progress

**Modules**  LocalJob, SchedulePanel

- [x] Samsung fixture checks passed for `scheduledJobs`.

Drafts constrained to title, delay, recurrence, theme and notification. Unknown fields rejected. Approval required before enabling. No support for generated executable modules or arbitrary data access.

- [ ] Enforce user approval, least privilege, audit, revocation, valid action schemas and cancellation before a proposed task runs.

### 22. Cron jobs and autonomous automation · Testing

**Modules**  FeatureStore, LocalJobs, SchedulePanel

- [x] Samsung fixture checks passed for `scheduledJobs`.

Local one-time or recurring reminder and theme actions. Editing, pause, resume, delete, run now, history, account binding and rescheduling after unlock on reboot or package replacement. Android can delay alarms. Verify after reboot and Doze. No general scheduled messaging, server jobs or background media processing.

- [ ] Exercise one-time, recurring and conditional actions, schedule edits, run now, pause, resume, history, failure notices and reboot handling. Distinguish local and server execution.

### 23. AI account manager · In progress

**Modules**  AiAccountAccess, BusinessRules, Prefs

- [x] Samsung fixture checks passed for `aiAccessGate`, `rules`.

Per-account opt-in and revocation for existing server-assisted template rewrites. Only active profile details are shown. Switch to review another account. Existing per-chat rules remain saved. No general server delegation, account enrollment, categorization or scheduled replies without an authorized backend contract.

- [ ] Check account name, photo, access selection, save, revocation, per-chat approval and audit boundaries. Test rules, summaries, priority and scheduled replies with an authorized service.

## Provider dependencies

WhatsApp describes [encrypted peer and relay transport](https://engineering.fb.com/2023/11/08/security/whatsapp-calls-enhancing-security/). The [business calling integration](https://docs.aws.amazon.com/end-user-messaging/latest/userguide/features-whatsapp-voice.html) requires business onboarding and recipient permission. No verified personal linked-device calling API is available to this build. The EXWA peer tests exercise its own signaling only.

[Duck.ai voice chat](https://duckduckgo.com/duckduckgo-help-pages/duckai/is-duckai-voice-chat-private) runs on the provider page. The site handles speech and its own conversation context. The app never silently copies a private conversation into the page.

The [single-open behavior](https://about.fb.com/news/2021/08/view-once-photos-and-videos-on-whatsapp/) is kept for protected media. The Save action applies to eligible ordinary attachments only.

## Build record

The [native changes](https://github.com/orubus-dev/exwhatsapp/commit/7a5284ef4cda511ad07c9fabeb630e7a95739a8b) and [Android changes](https://github.com/orubus-dev/exwhatsapp/commit/1195adf0cdef38e5b436264f7110cc1c5c2c8e58) are separate commits. APK SHA-256 is `63a77631fd8b6ac9135958ebbf4dc0c38cb8f0510c9823dee49d53a929918e14`.

- [x] The Lab APK is signed with the existing Lab certificate. ZIP integrity and all three bundled native binaries match the local build. The 191 source and asset files in the fixture matched the normal build tree.
- [x] Rust passed 83 tests. The live pairing test was intentionally left out to avoid disturbing linked sessions.
- [x] The bundled Duck library matched the locally built archive. All 79 release unit tests passed.
- [x] Android assembly and lint passed with zero errors and 57 warnings. The app JVM test task has no sources.
- [x] 131 named Samsung instrumentation checks passed in the isolated package. The test installation has no linked accounts.
- [x] Two capture-disabled peers negotiated audio and exchanged generated video frames on the Samsung. The test included incoming notification routing and teardown. No microphone, camera, Bluetooth, speaker, remote contacts or cross-network calls were used. Android emulator startup failed on this Mac, so its silent audio RTP test remains pending.
- [x] The glass alert, dropdown and sheet laid out on the Samsung. No shader compilation error was logged. The secure window prevented a screenshot comparison. The trusted Duck.ai page and its enabled voice chat control were detected on the final test. A previous cold load exceeded the first test window. Live speech was not sent.
- [x] The existing Lab installation was updated in place from version 65 to 66. Verified APK digest, unchanged linked account markers, both database file identities and the selected account. Both engine processes started. No startup crash appeared in the check interval. The temporary test packages were removed.
- [x] Downloads/EXWA existed after launch with no setup files left behind. The directory already existed on this device, so creation on a clean phone still needs a separate check.
- [ ] Recheck on another phone, at larger font scales, during account switches, on slow links and after a reboot. Inspect live calls, Status reactions, single-use media and voice replies on recipient devices before production release.

### Reproduction

Build the app and Android test APKs with the Gradle property `-PisolatedChecks`. Verify the application ID ends in `.checks64` and grant notification permission to that isolated app. Run the following commands against the test phone. The final test loads the public provider website without microphone permission.

```sh
adb shell am instrument -w app.orubus.exwa.checks64.test/app.orubus.exwa.HistoryChecks
adb shell am instrument -w -e loopback silent app.orubus.exwa.checks64.test/app.orubus.exwa.HistoryChecks
adb shell am instrument -w -e surfaces yes app.orubus.exwa.checks64.test/app.orubus.exwa.HistoryChecks
```
