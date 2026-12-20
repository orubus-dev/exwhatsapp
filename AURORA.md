# EXWA 0.3.25.1 • development ledger

## Keepsakes follow-up

The installed iOS-style chat showed a padded unread label. The 11.43.41 reference has a full-width band, numeric count and subtle header outlines. The count now comes from the same unread query as the boundary ID. The initial snapshot stays stable while later reads are acknowledged.

All explicit file exports use one destination helper. Modern Android publishes through MediaStore Downloads after a successful write. The Android document picker remains available on API 26–28. Save to device creates a shared copy. Automatic sticker imports, caches, private drafts, account state and protected media remain separate. Existing files are never migrated implicitly.

| Destination inside Downloads/EXWA | Save action |
|---|---|
| Photos, Videos | Chat viewer downloads, edited photos, video conversions, sound clips |
| Audio, Voice notes | Audio, voice recordings, WAV conversion |
| Status | Eligible Status media saved while the post is available |
| Stickers | Manual WebP export from a sticker or its editor |
| Orubus | Generated image downloads |
| Documents | Saved text and other documents |
| Exports | ZIP downloads and explicit chat JSON copies |

## Build 65 verification

The Samsung SM-S947U received 0.3.25.1-debug in place over Lab 64. Checksum verified on the installed APK. Both linked identity markers and original database files were retained, the same active account opened, both engine processes started and no EXWA crash was recorded during launch. The production package was left alone.

- APK SHA-256 `81afe094f54f1075d7ff26258cec89ec58e70044fbac972d4a7f9bebfbfcee8d`
- Gradle assembly and lint passed, zero errors and 57 warnings. No app JVM unit sources were present.
- The isolated device suite returned 126 passing results. The unread test covered zero, one and seven visible unread messages. Device storage tests verified duplicate-name handling, byte-for-byte text readback, image dimensions after PNG decoding, path validation, cleanup after a failed write and deletion of temporary fixtures. Downloads/EXWA was visible to the Android file manager.
- Device storage on Android 8–9, all editor and MIME combinations, and individual app-specific save buttons still need interactive acceptance. App-only favorites and preferences are intentionally private. No user conversations or protected media were exported during testing.

## Aurora base update

Each section tracks the requested behavior as a group. The evidence column distinguishes tests of individual changes from verification of the entire group. Unlisted checks remain pending.

| ID | Priority | Area | State | Modules | Dependencies, tests and remaining work |
|---|---|---|---|---|---|
| 2 | P1 | Status system improvements | Testing | UpdatesScreen, StoryPage, StatusActivityPage, session/action | Expandable text and media captions, separate view, like and reaction counts, reply previews, retained text actions. Test live receipt delivery, like removal and expiry with another client. No deleted media export. |
| 3 | P1 | Message editing | Testing | Prefs, ChatScreen, ChatTools, FeatureScreens | Global and per-chat Edited labels with history kept independently. Verify live edits across devices. The label setting is local. |
| 4 | P0 | Application refresh and crash management | Testing | CrashNet, RecoveryScreen, ExEngineService | Replaced destructive reset with refresh, reconnect, diagnostic export, nested crash causes and recovery guard. Verify recovery after a real service crash. |
| 5 | P1 | Chat interface improvements | In progress | ChatScreen, VoiceNote, QuoteCard | Composer order, type icons and reply cards. Review recorder lock, cancellation and slide gestures with IME and unusually large fonts. Full link, location and contact cards remain. |
| 6 | P1 | Unread messages and scroll restoration | Testing | HistoryReader, ChatScreen, store, api | Visible messages advance unread state. Restore per-chat reading anchor and offset over up to 25 pages. Test very old anchors, incoming messages during reading and font changes. |
| 7 | P1 | Presence and real-time activity | In progress | ContactActivity, session | Direct online, last seen, typing and audio activity have local checks. Verify both directions against real sessions. Media send presence depends on transport support. |
| 8 | P0 | Voice and video calls | In progress | DirectCallHost, DirectPeer, CallWire | Guard peer shutdown and select Android communication devices. Requires two foreground EXWA clients for a live voice/video test. Native WhatsApp call interoperability, background incoming calls and the original crash reproduction remain open. |
| 9 | P4 | Modern visual design system | In progress | Theme, glass | Typography, adaptive layout, rounded menus and loading surfaces. True refraction, dynamic highlights and a full contrast and motion audit remain. |
| 10 | P4 | Appearance and fonts | Testing | Theme, YouScreen | 14 bundled font families and independent message override. Check large type, emoji and fallback glyphs. Font licenses are packaged in assets/font_licenses. |
| 11 | P3 | Image, video and status editors | In progress | UploadStudio, UploadRender | Mirrored photo and video preview and rendering, redo and highlighter. Verify rotated sources, export quality, long clips and additional tools. |
| 12 | P0 | View-once media | Testing | ProtectedPhoto, pipeline | New inbound protected MP4 video support and V2 extension parsing. Use secure window and single-use in-memory playback. Verify delivery from another client. No ticket recovery for historical messages. Unsupported formats and expired attachments remain unavailable. |
| 13 | P2 | Application loading and performance optimization | Testing | MainActivity, HistoryReader, CallsScreen | Prioritize ten chats, load the remaining rows, use local call records and display skeletons. Large account timing and memory profiling remain. |
| 14 | P1 | Notifications | Testing | MessageAlerts, NotificationEngine | Resolve names and cached portraits, deduplicate, group and respect private previews. Verify real lock screen behavior on multiple Android versions. |
| 15 | P2 | Message forwarding | Testing | Audience, StickerShelf | Recipient search and confirmation, recent and group filtering. Verify partial failures and mixed batch forwarding. |
| 16 | P2 | New conversations and contact creation | In progress | ChatsScreen, ContactPicker | Android contact insert with separate fields and country code. Registration lookup and new group/community flows remain. |
| 17 | P3 | Group mentions and profile interactions | In progress | ChatScreen, ChatTools | Group @ picker, outgoing roster check, incoming name formatting and links through existing privacy gates. Suggestions currently cover known group senders. New silent members and older messages without mention metadata require additional sync. Profile action parity remains. |
| 18 | P3 | Stickers | Testing | StickerTray, StickerShelf | Saved sticker context menu, selection, favorite, forwarding and removal. Hash markers prevent automatic reimport. Pack removal stays separate. Full editor parity and synced-only batch selection remain. |
| 19 | P5 | Meta AI compatibility | Blocked | session, api | No verified supported Meta AI endpoint for this linked client. Requires an authorized integration and connection tests. |
| 20 | P5 | Orubus AI integration | Testing | OrubusScreen, OrubusVoice, OrubusPlugin, OrubusText | Voice loop, streamed text, web mode, image generation and photo understanding. Text draft import, basic markup, regeneration of the last text answer, optional encrypted history and personal instructions. Guest service availability varies. Full Markdown, arbitrary files, multiple saved threads, hands-free interruption and Bluetooth verification remain. |
| 21 | P5 | Orubus AI sandbox and extensibility | In progress | LocalJob, SchedulePanel | Drafts constrained to title, delay, recurrence, theme and notification. Unknown fields rejected. Approval required before enabling. No support for generated executable modules or arbitrary data access. |
| 22 | P5 | Cron jobs and autonomous automation | Testing | FeatureStore, LocalJobs, SchedulePanel | Local one-time or recurring reminder and theme actions. Editing, pause, resume, delete, run now, history, account binding and rescheduling after unlock on reboot or package replacement. Android can delay alarms. Verify after reboot and Doze. No general scheduled messaging, server jobs or background media processing. |
| 23 | P5 | AI account manager | In progress | AiAccountAccess, BusinessRules, Prefs | Per-account opt-in and revocation for existing server-assisted template rewrites. Only active profile details are shown. Switch to review another account. Existing per-chat rules remain saved. No general server delegation, account enrollment, categorization or scheduled replies without an authorized backend contract. |
| 24 | P0 | Engineering standards and testing | Testing | HistoryChecks, core tests | Build isolated fixture APKs with -PisolatedChecks. Verify that their package suffix is .checks64 before running HistoryChecks. Remaining live and multi-device checks listed above. |
| 26 | P0 | GitHub and final delivery | In progress | Gradle, Git, release workflow | Aurora Lab 64 installed and verified. Check the delivery report for the remote branch and final commit. Production signing uses the release workflow. |

## Reference review

Compared the supplied photo references with the composer, group member picker, chat replies, unread divider, gallery, status activity, long captions, notification actions, sticker tray and call controls. A separate local reference archive is excluded from this project. No real conversations or media are test fixtures.

### Screenshot comparison

| Reference time | Details checked against the code | Focused checks |
|---|---|---|
| 02.32.44 and 02.32.52 | Sticker picker, incoming sticker preview, pack and favorite actions. A removed item should stay removed during reimport. | incomingStickerLibrary, stickerEditor, stickerRemoval, stickerDuplicates |
| 03.01.28 | Separate account and settings buttons, filter strip, sliding navigation and independent assistant entry. | shortInbox, flatInboxFade. Exact movement remains a visual review. |
| 03.17.11, both images | Grouped notification rows, contact identity and inline reply. Android controls the expanded notification layout. | crossScreenNames, lastNotificationSurvives, notificationActions |
| 03.18.08 and 03.18.44 | Multiple selections in order, media preview, caption and reachable send control. | mediaEditBatch, composerPurpose. Check camera and keyboard overlap with a physical keyboard and display scaling. |
| 04.02.03 and 04.28.15–16 | Author and media type on the left of the quoted thumbnail, activity under the contact name and adaptive viewing. | quoteCards, adaptivePhoto, photoPan, adaptiveVideo |
| 11.43.30, 11.43.39 and 11.43.41 | Tinted Status quote inset with poster, caption and right thumbnail. Reply beneath. Plus at left, sticker in the field, camera and mic at right in the iOS layout. | statusQuote, statusReplyLayout, statusReplyPreview, composerParity |
| 11.18.46, 11.43.54 and 11.44.00 | Eye count on the selected post, horizontal post cards, audience pill, replies, views and reaction indicators. A reply alone cannot prove a read receipt. | statusActivity, statusReplyRows, statusOldestFirst, statusPrivacy |
| 11.49.50 through 11.50.07 | Music, cropping, stickers, pen tools, video trimming, mute, caption and text controls. Music comes from local files. Interactive service stickers and licensed music search remain unavailable. | photoSoundtrack, editedPhoto, editedVideo, mediaContrast, videoCompatibility |

The checks cover behavior and selected layout rules. They do not establish a pixel match, particularly for animation, blur or system controls.

## Verification of individual changes on 20 December 2026

| Change | State | Evidence |
|---|---|---|
| Native core | Verified | 81 offline tests passed, one live test ignored. Three Android ABIs built. |
| Android isolated fixture suite | Verified | 124 passing results and instrumentation code −1 on the Samsung SM-S947U. The fixture package was unlinked and removed after testing. |
| Refresh | Verified | safeRefresh retained the fixture sentinel. Real crash recovery remains to test. |
| Reading and editing | Verified | unreadSuffix, editedLabels, native partial read regression and history tests passed. |
| Mention parsing | Verified | groupMentions and native roster validation passed. Peer delivery remains to test. |
| Sticker library | Verified | stickerRemoval and stickerDuplicates passed, including manual resave after removal. |
| Assistant verification | Verified | 74 plugin unit tests in ten suites passed. The final Samsung run passed streamed text, image creation, photo recognition, speech synthesis, synthetic transcription and the voice round trip. An earlier live run reported provider busy. No real microphone, speaker, hands-free interruption or headset acceptance test. |
| Automation | Verified | scheduledJobs covered missed and repeated intervals, one-time expiry, unauthorized fields, and encrypted owner isolation. aiAccessGate checked that unlinked accounts cannot grant access. No live automatic replies were sent. |
| Text tools | Verified | orubusText covered editable UTF-8 import, size limits, binary rejection and fenced code. assistantProfile checked isolation and deletion. |
| Guest memory | Verified | guestHistory tested account isolation, history limits, prompt context and removal against the encrypted store. |
| Media and fonts | Verified | mirror, editedPhoto, editedVideo, videoCompatibility and bundledFonts passed. |
| Status data | Verified | statusActivity, statusOldestFirst, statusQuote, statusPrivacy, statusQueue and retainedScope passed using fixtures. |
| Device update | Verified | In-place update of the signed Lab APK from 63 to 64. Installed SHA-256 matched the artifact. Both identities and linked markers, both database inodes and active slot 2 were preserved. Launcher opened the second account, both engine processes ran and no app crash appeared in the startup log. |
| Android build | Verified | Assembly and lint succeeded. Zero errors, 57 warnings. The application JVM unit test task had no test sources. A clean test installation returned 123 passing results and a second run added handoffRestart for 124. Both returned success. The live provider check preceded the final receiver-only change. |

## Reproducing the checks

The Android plugin library in `app/libs` was built from the MIT-licensed `orubus-dev/duck-ai-plugin` revision `5c5b66ba6870f532d8e293335917b80b8dab2aad`. Its SHA-256 is `f632bc5469a5fc6cd3422eafe88c77c69bd2002c5cedadafd44f20815a8091b8`. The notice is packaged with the app.

Use a separate unlinked installation for instrumentation. Build both test APKs with `-PisolatedChecks :app:assembleExwaDebug :app:assembleExwaDebugAndroidTest`. Verify the application IDs before installation. Run `adb shell am instrument -w app.orubus.exwa.checks64.test/app.orubus.exwa.HistoryChecks` and then use `-w -e orubus synthetic` for the live provider checks. Only the second pass needs the provider. The synthetic voice check generates a test question on device, transcribes it offline, requests a text answer, checks its meaning, synthesizes it to a temporary file and removes the file. A failing capability cancels the result. Rebuild without `-PisolatedChecks` before delivering a Lab APK.

These are targeted results. A complete live-device acceptance pass with linked accounts, multiple screen sizes and two peers is still outstanding.
