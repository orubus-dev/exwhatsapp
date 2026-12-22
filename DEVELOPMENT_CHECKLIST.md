# EXWA 0.3.34 · Build 74 · Resonance

- [x] Replace both old 0.2.0 archives and the separately compiled event parser with one Android SDK built from Duck AI v0.5.0, commit `83c5bc5`. See [integration details](third_party/duck-ai/README.md).
- [x] Use the plugin's actual VoiceChat lifecycle, WebRTC media, data channel and per-account voice selection. Keep conversation history opt-in. Read Aloud runs with recording disabled.
- [x] Pass 82 selected SDK tests, compile EXWA and the isolated fixture, and run Android lint with 0 errors and 54 warnings.
- [x] Check the live provider on the API 36 emulator with synthetic inputs. After an initial service failure, a retest passed text, image generation, vision, voice channel, incoming audio energy, voice with context and a separate read-aloud run. No personal media or microphone input was used.
- [ ] Repeat with the Samsung microphone and speaker. Confirmation on older builds does not verify this SDK.
- [x] Pass silent peer audio negotiation and synthetic video RTP in a dedicated run.
- [ ] Recheck full emulator loopback. With host audio disabled, the general fixture returned 179 passes and timed out waiting for the separate peer call test. Its synthetic 4K camera path was unavailable.

# EXWA Lab 0.3.33 · Build 73

This combined build keeps version code 73 at the user's request. Identify the combined Lab APK by SHA-256 `cfc21e7a2fb253102371851e3f1b2a7fdca512ddb9b2fb708164e4bf97582991`.

- [x] Start a horizontal drag in the lower half of a status to seek immediately. Right moves forward and left moves back. The gesture keeps its original role across the centre line. Release resumes on the next frame.
- [x] Swipe left in the upper half for the next status, right for the previous one. Tapping Previous starts playback from zero. Resume after an app interruption still uses the saved position.
- [x] Hold the upper half to pause and clear the controls. Hold the lower half for speed and drag down to lock it. Swipe up for reply or your own activity. Swipe down to exit.
- [x] Release the mic to send. Slide left to discard or up to lock. The send icon ends a locked recording and sends it. Headphones open the preview with listen-once options. App interruptions never send a draft.
- [x] Remember voice-note playback speed per account across new notes and playback service restarts, including speed changes while paused.
- [x] Play consecutive voice notes from the same chat through a foreground service. Stop at other message types, protected or removed items, private chats and account boundaries. Audio focus loss and unplugging headphones pause playback.
- [x] Silence archived message alerts including mentions and replies. Dismiss existing alerts on archive. Keep independent mute settings, call alerts and status alerts.
- [x] Default to direct WhatsApp calling. Recover from a disconnected call session before an offer is created. Never automatically send an EXWA invitation or replay an uncertain offer.
- [x] Limit local busy and timeout handling to the current ringing attempt. Keep fresh redeliveries answerable. Only explicit declines should end ringing across devices.
- [x] Keep pending calls through sibling-only rejects. Wait for the caller’s termination or acceptance. Log call control categories without copying participant identifiers, arbitrary peer reasons or audio into these diagnostics.
- [x] Use the actual cutout bounds in immersive portrait chats. Keep the profile and back button on the left, calls and menu on the right. Use safe insets on narrow or rotated displays. Crossfade between blurred and sharp message bands behind the glass and brighten the composer.
- [x] Match account-local contact addresses for presence. Subscribe with a current contact token when available. Keep shared last seen until an update, disconnect or lifecycle stop. Expire stale online and typing states.
- [x] Preserve the user's microphone and camera choices across transient focus loss while ringing. Suppress capture during the loss. Keep minimized and background cameras paused. Use a feathered caller portrait behind voice controls.
- [x] Apply the app and private chat screenshot settings to normal profile photos. Keep protected media secure. Preserve the image transform when the larger photo arrives.
- [x] Display native call records as compact cards with duration or known outcome. Offer a callback or a locked voice recording. Refresh the open conversation on call record insertion and match incoming calls to the existing thread. Show an elsewhere outcome only on a matched offer.
- [x] Keep the conversation mounted beneath Contact Info. Animate opening and returning on the same canvas. Let the first page settle under the inbox transition and defer read handling while obscured.
- [x] Place top-level controls beside a central camera cutout in portrait immersive mode, reserving safe insets for narrow windows, visible system bars and large text. Add separate glass controls over the feathered call portrait. Remove the shared dark control strip.
- [x] Give individual incoming, voice and video call buttons clear centres, refracted edges and green/violet highlights. Only the separate portrait layer is sampled, including when controls scroll.
- [x] Display contact About briefly beneath the avatar ring. Read and edit the signed-in profile About, including optional emoji and expiry. Leave local notes separate. Import valid contact tokens during future history syncs and match a verified phone/LID alias on presence silence.
- [x] Route status likes as status reactions, restricting recipients to the author and sender devices. Handle removals and linked-device echoes. Keep chat reactions in a compact badge outside the original message.
- [x] Make background status downloads optional per account. Check active network, battery and privacy at download time. Scan the 24-hour feed and prioritise upcoming posts from the current author. On unmetered Wi-Fi, check once a minute for up to six items, up to 16 MiB each and 48 MiB per pass. On opted-in mobile data share the existing 8 MiB per five minutes across up to three items. Exclude roaming, Data Saver and protected items.
- [x] Feed verified segments to the status and chat video players while a download continues. Verification uses the [video sidecar field](https://github.com/wppconnect-team/wa-proto/blob/main/WAProto.proto) and [segment authentication](https://github.com/sigalor/whatsapp-web-reveng). A missing or incompatible sidecar, final segment, or MP4 with an index at the end can require waiting for the entire file. Publish the cache only after whole-file verification.
- [x] Confirm background downloads after the in-place Samsung update. Both accounts completed six of six attempts in their first unmetered Wi-Fi batch. These are account-wide counts. Coverage of a specific author is unverified.
- [ ] Verify startup and continuous playback with a newly received video and a large multi-post status over a mobile connection.
- [x] Compress large chat and status videos when savings justify re-encoding, skip redundant passes and keep Original available as a document. Re-encoding can lose detail.
- [x] Accept supported view-once photo references with a trusted CDN URL and decode in memory. Treat the entire incoming bubble as the tap target. Wait for secure viewer layout, retry a memory-constrained decode with a smaller bitmap, and keep the normal single-use open. Distinguish a notice with no file from a deliverable item. A subsequent matching delivery can fill a notice without incrementing unread twice. The native engine still consumes the open before Android finishes decoding.
- [x] Target 1080p at 30 fps in Full HD and 720p at 30 fps in Smooth HD. Use capture timestamps, coalesce picture refreshes, bound the outgoing queue, wake on camera frames and adapt resolution under sustained pressure. Use the hours field on long calls.
- [x] Offer 4K camera input on supported devices with HD output. Sending a native 4K stream failed a live receiving-phone check and is disabled. No 90 or 120 fps call option.
- [ ] Verify shared presence, real like and unlike visibility and new protected-photo delivery on consenting devices. The peer controls what profile and presence data is shared.
- [ ] Verify long calls and adaptive resolution across networks. Neither call path imposes a connected duration cap. Media failure, signal loss or remote termination can still end a call.
- [ ] Investigate intermittent early termination of ringing on linked devices. Earlier tests received a remote rejection after roughly five seconds. Subsequent voice and video calls connected. Never automatically redial.

### Verification

Both account identity markers and the active slot were preserved during in-place Samsung updates. Both accounts were configured for Full HD and Wi-Fi plus mobile preloading. The user confirmed the previously unavailable status feed played. A live test started at 1080p, adapted to 720p, exercised 4K capture with HD output, and exchanged audio and video through the final sample at 2 minutes 35 seconds. The final queue scheduling changes came after this call. No live call is implied by synthetic media checks.

The final Samsung run returned 183 passing Android checks, including notice routing, no automatic opens and the live status gesture fixture. Separate checks passed for background note playback, remembered speed, synthetic media, the scrolling call lenses and a synthetic photo drawn inside the secure viewer. Test playback rendered a frame with only the first 64 KiB of the fixture present. The test profile has no paired accounts. Lint reported 0 errors and 54 warnings.

The status upper-half hold assertion failed intermittently. On the latest failure, Android paused and destroyed the isolated test activity before the assertion ran. The same package passed all checks with its gesture fixture in the foreground. The earlier interruptions were not independently diagnosed. The offline Rust library suite passed 117 tests. No live pairing was attempted. The Android tests use an isolated package. No live status or profile edits were made during verification.

# EXWA 0.3.32 · Drift

## Implemented

- [x] Hide and restore status authors, rewind on a side hold and horizontal drag, and prefetch the next eligible post within a network budget.
- [x] Offer status deletion from the eye menu for eligible posts with a recorded original audience. Check authorship, expiration and deletion before sending.
- [x] Preserve incoming reactions and support toggling your own. Show opened receipts for supported view-once items and keep protected replies free of media and captions.
- [x] Accept Android text and media shares, review destinations and offer Status for supported content. Remove the five-recipient picker cap, deduplicate recipients and preserve per-item retry tracking.
- [x] Add Bellota, AMOLED black, quieter glass highlights, draggable navigation, rounded content clipping, and optional clear display. Preserve existing appearance choices.
- [x] Add voice note speeds, quick reply scope and immediate send, document auto-scroll, reading controls, and a choice of device speech or optional Azure Speech with a session token.
- [x] Minimize direct calls into a banner, request Android consent to share the screen in supported direct video calls, adjust video pacing, retry camera switching and add Kitten freckles and Silver grain.
- [x] Use the upstream 0.5 voice event parser with the existing WebRTC implementation. Open AI images in a zoomable viewer and allow an offline English transcript to become a draft for user review.
- [x] Open a visible chat, prepare a reply or open automation and account settings from a local Orubus command.

## Boundaries and follow-up

- [ ] Verify both endpoints on a new live video call, including minimization, camera switching and consent-based screen sharing. Group calling requires a separate multiparty implementation.
- [ ] Verify deletion on a recipient device. Older posts without their original audience cannot use remote deletion.
- [ ] Check real-world attachment startup latency. Prefetch still authenticates complete files before playback. Protocol limits still apply to mentions and forwarding.
- [ ] Test a configured Azure voice. Reading aloud requires extractable text. Chat transcripts require the offline model.
- [ ] Expand automation workflows with explicit user review. Commands do not authorize unattended bulk messages or new account access.

# EXWA 0.3.31 · Delivery

- [x] Preserve the database and write-ahead log on repeated startup errors.
- [x] Commit the complete device registration batch and its cursor together. Test rollback on a failed write.
- [x] Identify failures before submission separately from missing server acknowledgments. Keep uncertain messages for manual review.
- [x] Allow up to three independent conversations to send concurrently with one media upload at a time. Preserve order within a chat.
- [x] Check recovery on a separate copy before replacing a damaged store. Verify that the affected account receives server acknowledgments again.
- [ ] Measure tap-to-acknowledgment latency across weak and strong connections with the same device and network conditions.

## EXWA 0.3.30 · Sonar development checklist

[Section 2–23 implementation and acceptance report](SONAR.md)

- [x] Integrate the direct one-to-one call host with the current linked session and verify outgoing audio to a separate WhatsApp phone.
- [x] Test H.264 encoding, decoding, media gating and a live video connection with frame transfer in both directions.
- [x] Correct front-camera preview and transmitted orientation, prevent predictive frame corruption after a dropped reference and verify the corrected orientation in a second live video test.
- [x] Confirm a microphone-enabled Orubus session with an audible provider response.
- [x] Confirm sharp two-way pictures, 720p transmission and both thumbnail swaps in a two-phone test.
- [ ] Run a controlled poor-link test and measure long-session stability.
- [x] Verify Duck.ai voice, context and Read Aloud against the live service using synthetic text and measured incoming audio.
- [x] Add group, community and channel creation with response validation and a duplicate submission guard.
- [x] Add profile photo actions, animated sticker editing, album previews and status batch safety.
- [x] Scope local automation history and recovery to each owner, with explicit review before restoring paused rules.
- [ ] Verify incoming calls, Bluetooth transfers, call interruption and poor-network behavior on multiple device types.
- [ ] Confirm live creation, status reactions, permissions, single-use media delivery and cross-client edits on test accounts.
- [ ] Confirm an authorized Meta AI transport and an account-management server before enabling those integrations.
- [ ] Complete remaining editor and accessibility tests in SONAR.md.

- [x] Adjust contrast, reflections and saturation in the lens shader. Measure live changes with red, blue and black backgrounds and check for color drift along a white rim.
- [x] Verify 159 isolated Samsung checks, live chat, vision, image generation, synthetic voice and receive-only audio. Verify both account identities after the Samsung in-place Lab installation.
- [x] Route explicit image requests in Orubus, separate the art model from the chat picker, handle partial images, preserve drafts and stop on explicit image refusals.
- [x] Make menus, message actions and inputs use shared continuous corners, neutral glass optics, and a safe fallback for cached layers.
- [x] Position the sheet lens inside the movable content and scope each full-screen settings dialog to its own background.
- [x] Add gallery wallpaper selection, cross-chat document search and zoom controls.
- [x] Add in-app Camera2 photo and video capture, filter previews and MP4 compaction.
- [x] Add incoming presentation, outgoing video quality controls, and theme-aware Orubus screens.
- [ ] Verify live capture and recorded audio with both cameras, permission changes, background interruptions and orientation changes.
- [ ] Verify an incoming call from a second phone, including the cold-start and visible-app paths, and measure Full HD under load.

## Earlier release history

## EXWA 0.3.28 · Prismwave development checklist

[Prismwave review of sections 2–23, including pending acceptance tests](PRISMWAVE.md)

- [x] Search and open captioned documents, render two PDF pages and exclude deleted and single-use files.
- [x] Check layer placement and export, forwarding retry boundaries, Status updates and a 2,200-message bookmark.
- [x] Verify isolated Samsung tests, local RTC peers, live glass rendering, build and lint.
- [ ] Complete a real two-phone call and verify Bluetooth and background handoff.
- [ ] Verify incoming single-use media and Status interactions across live devices.
- [ ] Resolve voice session rejection and verify inbound audio. Check provider support for personal calling, bot messaging and creation operations.
- [ ] Extend approved local rules to managed server workflows. Review the remaining acceptance criteria in PRISMWAVE.md.

## Earlier release history

## EXWA 0.3.27 · Tide development checklist

[Tide implementation audit and prioritized tasks](IMPLEMENTATION_AUDIT.md)

**Release test update** · The Android build passed lint with 0 errors and 56 warnings. The latest two isolated runs passed 138 checks each. The native voice provider rejected session setup with HTTP 400. Voice and Read Aloud remain blocked.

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

**Modules**  DirectCallHost, DirectPeer, ActiveCallService, CallWire

- [x] Samsung fixture checks passed for `callMatching`.

Emulator tests use a silent audio source. Physical device tests disable capture and check negotiation, synthetic video and call notifications separately. Audio focus, communication routing and an interruption guard protect capture. The per-account microphone service has notification hangup and camera pause. Still requires a real two-account test, Bluetooth and network handoff, background service endurance, and reproduction of the reported crash. Ordinary WhatsApp interoperability remains blocked.

- [ ] Exercise incoming and outgoing voice and video, answer, decline, cancel, timestamps, mute, camera flip, speaker, Bluetooth, missed calls, history, reconnect, permission denial and foreground transitions.

### 12. View-once media · Testing

**Modules**  ProtectedPhoto, pipeline

- [x] Samsung fixture checks passed for protected decode, sender alias matching, staging, bubble eligibility, export type detection and secure photo rendering.
- [x] Offer a package-scoped WhatsApp handoff on a notice with no payload. The Samsung resolved the chat intent without launching WhatsApp. Require a new tap to open if a file arrives while the prompt is visible.
- [ ] Verify the handoff in the correct receiving account and confirm the primary client has the original file.
- [ ] Check fresh delivery from a stock client. On the receiving account, five notices in the preceding hour, including the latest test, mapped to one routable conversation. None had an attached file or pending media ticket. Verify full delivery separately with a consenting sender. No media from either linked account was opened for testing.

Long press Send on a plain draft to confirm a view-once photo card. Text is rendered into the image without a text caption. Long press a recorded voice note’s Send control for listen-once audio. Recipient compatibility still needs verification. V1, V2 and extension envelopes, bounded upright image decoding on Android 9+, secure in-memory video and retry before ticket redemption. Test real sender delivery and orientation. Expired, consumed and missing tickets cannot be replayed.

- [ ] Open one fresh photo and one fresh video from a test sender once, retry an interrupted download, close and verify that no shared copy exists without a confirmed export. Retained ordinary media follows its separate rules.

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

Filters for each type of reported activity are in the eye panel menu. Status hearts target the original Status ID through messages.react. Expandable text and media captions, separate view, like and reaction counts, reply previews, retained text actions. Test live receipt delivery, like removal and expiry with another client. No deleted media export.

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

The first ten chats bypass full contact matching. Remaining rows update asynchronously. Local calls and layout-specific loading placeholders cover incomplete lists. A Samsung fixture loaded ten of 2,000 indexed conversations in 10 ms. This query timing excludes app launch. Large account timing and memory profiling remain.

- [ ] Measure time to first ten cached conversations, remaining background refresh, cache reuse, shimmer and memory on large lists.

### 15. Message forwarding · Testing

**Modules**  Audience, StickerShelf

- [x] Samsung fixture checks passed for `forwardSearchViewport`, `forwardTargetIdentity`.

Recipient search and confirmation, recent and group filtering. Verify partial failures and mixed batch forwarding.

- [ ] Filter contacts and recent chats, select multiple recipients and verify order, preview, confirmation and delivery of supported attachments.

### 16. New conversations and contact creation · In progress

**Modules**  ChatsScreen, ContactPicker

- [x] Samsung fixture checks passed for `contacts`, `transferredContactsAndStickers`.

Android contact insert with separate fields and country code. Explicit registration checks require a primary device matching the exact number. An incomplete result stays unconfirmed. Live verification, new group, community and channel creation remain.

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

Liquid Glass removes opaque backings and lets scroll content pass under the dock. Android 13+ uses a refracting shader, Android 12 uses blur, and earlier devices use frosted surfaces. The AGSL renderer handles distinct window coordinates, menu geometry and glass surfaces in chat and call controls. Shared components cover 40 alerts, 14 dropdowns, six bottom sheets and the custom Orubus popup. Full-screen media and system windows keep their own semantics. Cross-device contrast, high font scales and GPU costs require further review.

- [ ] Test menus over moving backdrops with blur, refraction, highlights, motion and contrast. Verify Material mode, reduced capability fallback and small screens.

### 10. Appearance and fonts · Testing

**Modules**  Theme, YouScreen

- [x] Samsung fixture checks passed for `bundledFonts`.

14 bundled font families and independent message override. Check large type, emoji and fallback glyphs. Font licenses are packaged in assets/font_licenses.

- [ ] Check 10 or more licensed fonts, preview, independent message styling and persistence after restart.

## P5

### 19. Meta AI compatibility · Blocked

**Modules**  session, api

Bot-addressed chats now show a read-only explanation. No verified supported Meta AI endpoint for this linked client. Requires an authorized integration and connection tests.

- [ ] Check explicit errors for unsupported Meta AI conversations. Requires an authorized endpoint and supported message types.

### 20. Orubus AI integration · Testing

**Modules**  OrubusScreen, OrubusActions, OrubusPlugin, OrubusLive, OrubusVoice, OrubusStudio

- [x] Samsung fixture checks passed for `voiceRelay`, `voiceTranscript`, `guestHistory`, `orubusText`, `assistantDropBounds`.

The Orubus screen now uses a native composer, prompt and response menus, separate dictation, animated image creation and an opt-in encrypted thread archive. Hold a message to copy, select or share text. The waveform opens the native voice controls. Check stream negotiation, audible playout, microphone, interruptions and headset routing separately.

- [ ] Verify text streaming, code formatting, files, images, voice, retry, generation, response interruption, retained context and memory deletion on each account.

### 21. Orubus AI sandbox and extensibility · In progress

**Modules**  LocalJob, SchedulePanel

- [x] Samsung fixture checks passed for `scheduledJobs`.

Drafts constrained to title, delay, recurrence, theme and notification. Unknown fields rejected. Approval required before enabling. No support for generated executable modules or arbitrary data access.

- [ ] Enforce user approval, least privilege, audit, revocation, valid action schemas and cancellation before a proposed task runs.

### 22. Cron jobs and autonomous automation · Testing

**Modules**  FeatureStore, LocalJobs, SchedulePanel

- [x] Samsung fixture checks passed for `scheduledJobs`.

Local one-time or recurring reminder and theme actions. Editing, pause, resume, delete, run now, history, account binding and rescheduling after unlock on reboot or package replacement. Android can delay alarms. Verify after reboot and Doze. One-time text scheduling is restricted to user-selected direct chats, with a separate review, account fingerprint check, privacy exclusions and a one-hour delivery window. The engine checks the block list at dispatch and rejects unconfirmed targets. Model output cannot select recipients. Verify live delivery. General server jobs, backups and background media processing remain open.

- [ ] Exercise one-time, recurring and conditional actions, schedule edits, run now, pause, resume, history, failure notices and reboot handling. Distinguish local and server execution.

### 23. AI account manager · In progress

**Modules**  AiAccountAccess, BusinessRules, Prefs

- [x] Samsung fixture checks passed for `aiAccessGate`, `rules`.

Per-account opt-in and revocation for existing server-assisted template rewrites. Eligible profiles can be reviewed and changed independently in one screen. Identity matching and account locks gate access. A locked secondary profile must be opened separately. Availability of name and picture depends on the cached profile. Existing per-chat rules remain saved. No general server delegation, account enrollment, categorization or scheduled replies without an authorized backend contract.

- [ ] Check account name, photo, access selection, save, revocation, per-chat approval and audit boundaries. Test rules, summaries, priority and scheduled replies with an authorized service.

## Provider dependencies

WhatsApp describes [encrypted peer and relay transport](https://engineering.fb.com/2023/11/08/security/whatsapp-calls-enhancing-security/). The [business calling integration](https://docs.aws.amazon.com/end-user-messaging/latest/userguide/features-whatsapp-voice.html) requires business onboarding and recipient permission. No verified personal linked-device calling API is available to this build. The EXWA peer tests exercise its own signaling only.

The Orubus plugin negotiates a WebRTC audio stream through the provider relay. Voice and text are separate sessions. Voice never falls back to a web chat, bundled voice model or Android speech synthesis. The plugin still uses Chromium internally for regular SDK initialization.

The [single-open behavior](https://about.fb.com/news/2021/08/view-once-photos-and-videos-on-whatsapp/) is kept for protected media. In EXWA on Android 10 and later, Download in the live photo or video viewer is an explicit extension for media the user owns or has permission to retain. The user confirms permission for each export. EXWA relies on the user’s confirmation and cannot independently verify the grant. A confirmed copy outlives the viewer. No automatic export, replay, batch save or recovery from a missing attachment is provided.

## Tide verification

- [x] Android debug app and isolated instrumentation compiled. Android lint reported zero errors and 56 warnings. Gradle found no JVM unit tests in the Android app.
- [x] All 85 native tests passed, including the single-contact registration response and protected voice-note envelope. The live pairing test is excluded to preserve active links.
- [x] Live text, generated artwork and a photo question passed on the Samsung using synthetic input. No personal chats or microphone audio were transmitted.
- [x] The Duck plugin matched the locally built library and all 79 unit tests passed.
- [x] In an isolated Samsung run, 138 checks passed including draft-to-photo conversion, single-use staging, unread restoration, edit metadata, scheduling, AI thread separation and call resource release. Silent peers negotiated audio and transferred synthetic video. This does not verify a two-phone call.
- [x] The web chat entry point was removed. The Samsung fixture tests voice with microphone permission denied, recording disabled and speaker output disabled.
- [ ] Verify a spoken conversation with consent, including microphone and audible output on a second device.
- [ ] Verify real calls between separate devices and receiving-client behavior for one-use audio, photo cards, Status likes, replies and scheduled messages. Reproduce the original calling crash on the affected device if it persists.
- [ ] Personal WhatsApp calls have no implemented interoperable signaling path. Business voice onboarding does not cover personal linked-account voice or video calls.

## Previous build record · Lucent 0.3.26

The [native changes](https://github.com/orubus-dev/exwhatsapp/commit/7a5284ef4cda511ad07c9fabeb630e7a95739a8b) and [Android changes](https://github.com/orubus-dev/exwhatsapp/commit/1195adf0cdef38e5b436264f7110cc1c5c2c8e58) are separate commits. APK SHA-256 is `63a77631fd8b6ac9135958ebbf4dc0c38cb8f0510c9823dee49d53a929918e14`.

- [x] The Lab APK is signed with the existing Lab certificate. ZIP integrity and all three bundled native binaries match the local build. The 191 source and asset files in the fixture matched the normal build tree.
- [x] Rust passed 83 tests. The live pairing test was intentionally left out to avoid disturbing linked sessions.
- [x] The bundled Duck library matched the locally built archive. All 79 release unit tests passed.
- [x] Android assembly and lint passed with zero errors and 56 warnings. The app JVM test task has no sources.
- [x] 131 named Samsung instrumentation checks passed in the isolated package. The test installation has no linked accounts.
- [x] Two capture-disabled peers negotiated audio and exchanged generated video frames on the Samsung. The test included incoming notification routing and teardown. No microphone, camera, Bluetooth, speaker, remote contacts or cross-network calls were used. Android emulator startup failed on this Mac, so its silent audio RTP test remains pending.
- [x] The glass alert, dropdown and sheet laid out on the Samsung. No shader compilation error was logged. The secure window prevented a screenshot comparison.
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
