# ExWhatsApp implementation audit

**20 December 2026 · Android Lab 0.3.27 · Source and test review**

This audit covers the attached brief from Status through delivery. It distinguishes what the local source contains from what ran on the Samsung. A passing isolated test checks a specific behavior. It cannot establish that a second phone received a message, heard audio or displayed a particular screen. The linked installation was kept separate.

## What you can try in Orubus

- Hold a prompt for its time, Copy, Select text and Share prompt. Hold a reply for the matching response actions. The most recent eligible answer also offers Regenerate. Select text opens a read-only selection panel where Ask Orubus adds the selection to your draft. Older saved entries without timestamps omit the time.
- The share prompt at the top offers a text copy through the Android chooser. It creates no public link. Feedback buttons are local to the visible response. They do not submit ratings to a provider.
- The top left menu opens saved conversations when history is enabled, model selection, settings and a route back to EXWA. The new chat button appears during a conversation. The plus opens tools. The mic dictates an editable draft. The waveform starts a separate voice session.
- Image creation displays an animated preview area until the provider returns an image. Use Save to keep artwork. The conversation archive stores text. It does not persist generated image bytes.
- Voice uses the plugin’s direct WebRTC signaling. Microphone permission is required for live conversation. The phone’s dictation service can help compose a draft. Orubus has no browser chat or bundled voice model. Voice test results are listed below.

## Checklist cross-check

| Brief | Implemented in source | Limits and outstanding checks | Evidence to inspect |
|---|---|---|---|
| 2 · Status | The eye opens per-post viewers, counts, times, likes, reactions and replies. Activity refreshes on events. Reply cards resolve quoted text and available thumbnails. Read more expands long posts. Hearts use a reaction addressed to the Status ID. | A separate recipient still needs to verify how a like appears. Missing receipts cannot be supplied locally. Retained posts have a touch menu and batch selection. Save and Forward export eligible text. They do not recover deleted media. | StoryPage, StatusActivityPage, RetainedActions, core/src/session/action.rs · statusActivity, statusReplyPreview, retainedScope |
| 3 · Edited messages | Global and chat-specific Edited visibility, local history and stable message references. | Display preferences apply to this device. Synchronization during edits on two linked clients needs a live test. | ChatScreen, ChatTools, Prefs · editedLabels, editHistory |
| 4 · Refresh and crashes | Refresh EXWA replaces destructive recovery. Reconnect, recovery guard, trace collection and report copy/export are present. | A controlled service crash and recovery with real accounts remains unverified. No user data was cleared for testing. | RecoveryScreen, CrashNet · safeRefresh |
| 5 · Chat | Compact composer, send action, voice recording, preview, playback, voice replies, quoted media, link, contact, location and document previews. | Check all keyboard sizes, locked recording gestures and received media on a second client. | ChatScreen, VoiceNote, QuoteCard, MessageCard · composerParity, voiceReplies, messageCards, opusPlayback |
| 6 · Unread | First unread navigation, saved message anchor and offset, advancing read position for visible messages. | Restoration searches up to 25 pages. The exact 13 of 20 example with concurrent arrivals remains a manual test. | HistoryReader, ChatScreen · unreadDivider, unreadSuffix, paging |
| 7 · Presence | Online, last seen, typing and recording events when exposed by the transport. | Privacy and transport determine availability. No universal sending-media signal was verified. | ContactActivity · presence |
| 8 · Voice and video calls | EXWA peer signaling, permission checks, answer, decline, hangup, ongoing notification, audio routing, video controls and resource cleanup. | EXWA peers only. Calling an ordinary personal WhatsApp client is unavailable. No successful two-device call has been established in this review. | DirectPeer, DirectCallHost, ActiveCallService · callMatching, callLifetime |
| 9 · Glass and themes | Refracting shader on Android 13+, blur on Android 12, simpler fallback below that, shared menus, sheets, alerts, themes and transitions. | Screen coverage, low-end performance, large fonts and accessibility still need review. Orubus uses the requested solid black chat surface in dark mode. | ExwaGlassEngine, LiquidSurfaces, Theme · themeContrast, keyboardFadeBounds |
| 10 · Fonts | 14 packaged font files, licenses, previews, global selection and a separate message font setting. | Verify multilingual and emoji fallback at large text sizes. | res/font, assets/font_licenses · bundledFonts |
| 11 · Editing | Image and video transformations, crop, rotate, mirror, trim, timeline, mute, drawing, text, overlays, undo/redo. Photo brushes include highlighter, blur and mosaic. | Full editor parity for sticker creation, forwarding and existing media is incomplete. Recheck rotated and long exports. | UploadStudio, UploadRender · editedPhoto, editedVideo, photoBrushes, mirror |
| 12 · View once | Supported wrapped images and videos, protected viewer, one-use staging, audio envelopes, text rendered as a photo card. | A text card is an image. Expired and consumed tickets remain unavailable. Verify real recipient behavior. | ProtectedPhoto, pipeline · protectedDecode, viewOnceStaging, singleUseCard |
| 13 · Loading | First ten cached conversations load before full contact resolution. Remaining data refreshes asynchronously. Local call records and loading skeletons are present. | A fixture measured the first ten database rows in 13 ms. That excludes launch, media and synchronization. No complete cold-start benchmark for two live accounts. | HistoryReader, CallsScreen · startup64, shortlistPriority |
| 14 · Notifications | Monochrome chat icon, grouped alerts, contact names, cached pictures, private previews, direct reply and mute handling. | Verify Samsung lock-screen routing, both accounts and delivery under battery restrictions. | MessageAlerts, NotificationEngine · alertAuthors, groupedAlerts, notificationActions |
| 15 · Forwarding | Recipient selection, search, recent chats, groups, multi-select, preview and confirmation. | Check mixed media, partial failures and actual delivery. | Audience, ForwardMessage · forwardTargetIdentity, forwardSearchViewport |
| 16 · Compose and contacts | New-chat shortcut, contact form, country code and explicit single-number registration check. Android Contacts chooses the destination. | The fixture did not confirm a registered number. New group, community and channel creation are incomplete. | ChatsScreen, NewContact · contacts, publicContactCode |
| 17 · Mentions and profiles | Known participant suggestions, formatted mentions, identity checks and participant links. Avatar and media controls exist. | Silent or unsynced members and older messages may lack names. Profile actions vary by screen. | ChatScreen, ChatTools · groupMentions, crossScreenNames |
| 18 · Stickers | Automatic incoming library, deduplication, edit, save, favorites, pack changes, multi-select and local deletion. | Full editor parity and batch actions for synced-only items remain incomplete. | StickerTray, StickerShelf · incomingStickerLibrary, stickerDuplicates, stickerRemoval |
| 19 · Meta AI | Unsupported conversations show an explanation. | No working Meta AI messaging integration. | Session and bot-address handling |
| 20 · Orubus | Plugin-backed streaming text, photo questions, image generation, file import, code blocks, regeneration, limited recent context, opt-in encrypted history and up to 12 archived chats. | File import is bounded UTF-8 text or JSON. Context is limited to six exchanges and the prompt budget. Live voice does not restore a previous call. | OrubusScreen, OrubusConversation, OrubusLive · guestHistory, orubusThreads, voiceTranscript |
| 21 · Sandbox | Approved, schema-limited task drafts with validation and account checks. | No general execution environment for AI-created modules or arbitrary access to protected data. | LocalJobs, SchedulePanel · scheduledJobs |
| 22 · Automations | Local one-time and recurring reminders and themes, job controls, history, restart scheduling, reviewed one-time direct-chat messages. | Android may delay jobs. General event triggers, arbitrary action chains, backups, summaries and server cron are incomplete. | LocalJobs, FeatureStore · scheduledDispatch, scheduledTextRules |
| 23 · AI accounts | Account selection, identity and lock checks, opt-in, revoke, audit boundaries and eligible server-assisted template rewrites. | General autonomous account management, categorization, priorities and summaries remain incomplete. | AiAccountAccess, BusinessRules · accountAccessGuard, aiAccessGate |
| 24–26 · Engineering and delivery | Debug build, lint, plugin tests, isolated phone tests and this audit. | Cross-device and network testing remains open. Production signing and publication run in the tagged Android workflow. | Main branch, [repository](https://github.com/orubus-dev/exwhatsapp) |

## Remaining tasks by priority

### P0 · Stability and data

- [ ] Reproduce the call-start crash with a stack trace if it recurs. Test denied and revoked mic/camera permission, a second incoming call, screen lock, backgrounding, headset changes and repeated hangup. Confirm audio mode returns to normal.
- [ ] Run Refresh EXWA after a controlled crash with two linked test accounts. Compare accounts, preferences, media, messages and outboxes before and after. Confirm report export and loop protection.
- [ ] Test incoming photo, video and voice envelopes with a second sender, including interrupted downloads, unsupported formats and expired items. Respect one-use restrictions. Only authorized retained media can be saved or reopened.

### P1 · Everyday messaging

- [ ] Check Status likes, unlike, views, replies, reactions, poster names, thumbnails and expiry against a separate receiving client. Verify long text above the input bar. Test batch save, forward and delete on eligible retained content.
- [ ] Verify local Edited display choices under live edit and reply synchronization. Stress-test unread restoration at the 13th of 20 messages with a new arrival.
- [ ] Test Send position and voice-note height, waveform, lock and slide-to-cancel with multiple keyboards. Check every quoted media type, editable draft and caption.
- [ ] Verify both directions of presence with privacy overrides. Check notification names, portraits, inline actions, grouping, app icon and account routing on a locked device.

### P2 · Calls, speed and creation

- [ ] Prove a two-device EXWA audio and video call, including reconnection and history. Establish an interoperable supported calling path before offering personal WhatsApp calls.
- [ ] Benchmark cold launch and progressive loading with large accounts. Check Groups, Communities, Status and Calls for stale caches, jank and skeleton layout.
- [ ] Check forwarding previews, group and contact filters, multi-select, confirmation and partial failures for large attachments.
- [ ] Finish group, channel and community creation. Confirm number lookup, country code selection, Android storage destination and navigation with registered and unregistered test contacts.

### P3 · Editors and identities

- [ ] Close editing gaps across status, chat, stickers, existing files and forwarding. Compare text controls, fonts, crop, trim and exported results for rotated images and long videos.
- [ ] Test sticker long-press position and separate pack, favorite and device removal. Complete batch support for synced-only stickers.
- [ ] Complete mention resolution for unsynced group members and profile actions for photo, download, forward, sticker and direct message.
- [ ] Investigate authorized Meta AI transport. Keep explicit failure feedback until supported.

### P4 · Appearance

- [ ] Check glass refraction and blur on moving backgrounds, keyboard and modal layers. Test Material 3 contrast, reduced motion and font fallback across themes, screen sizes and accessibility scales.

### P5 · Orubus and automation

- [ ] Resolve the provider’s HTTP 400 session rejection. Verify incoming audio energy, audible output, read-aloud, interruption, mic mute and headset routing separately. Do not substitute system speech or a web chat.
- [ ] Check saved and temporary chats across both accounts. Improve longer context, selection, accessible popup positioning, file handling and interruption recovery. Verify the composer against the real keyboard on a linked test profile.
- [ ] Expand the restricted task format into permission-controlled modules. Add approved workflows, conditions, event triggers, execution history and failure recovery. Verify scheduled actions after reboot and Doze.
- [ ] Extend designated account rules to authorized server processing, priority detection, summaries, approval queues and auditable revocation.

## Verification record

- The debug APK compiled and its signing certificate, archive integrity, package ID and three native ABIs were checked. Android lint reported 0 errors and 56 warnings. Gradle reported no Android app JVM unit test sources.
- The rebuilt Orubus plugin passed 79 unit tests with no failures or skips. The Samsung passed 138 isolated checks twice. The indexed first-ten query took 13 and 14 ms.
- The Samsung returned the expected reply to a synthetic text question, recognized a red test image and produced image bytes for a blue cup request. The three checks used a prior build of this pass. The subsequent changes to voice signaling and layout were tested separately.
- **Voice is blocked.** Relay discovery succeeded, but the session endpoint returned HTTP 400 ERR_BAD_REQUEST after two request formats. No voice session or audible reply was verified. Read Aloud depends on the same service. The fixture had no microphone permission. The failed connection does not establish a volume or speaker defect.
- The first UI test hit an Android PixelCopy error when a dialog surface was unavailable. The test now retries and handles that case. Subsequent Samsung runs passed the long-press handler and rendered test layouts in light and dark mode. PixelCopy cropped the bottom of one capture. Drawing the same view directly showed the full composer. Check with the physical keyboard open.
- The installed Lab package was checked at 0.3.26. The test used a separate package. Keep the linked app installed. The locally verified Lab APK uses the existing debug certificate. Production APKs have separate application IDs.
- Local commits preceding the Orubus changes are `5698ee0`, `01234a9`, `abbecdd` and `a5c289a`.
