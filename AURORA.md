# EXWA 0.3.25 • development ledger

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
| 20 | P5 | Orubus AI integration | In progress | OrubusScreen, DuckPage | Optional encrypted local guest conversation, clear history and separate bounded prompt context. Web tools available from settings. Full plugin integration, streaming, code rendering, attachments, regeneration and native voice conversation remain. |
| 21 | P5 | Orubus AI sandbox and extensibility | Pending | Orubus permissions | Define extension permissions, resource budgets, audit logging and recovery before allowing generated modules to run. |
| 22 | P5 | Cron jobs and autonomous automation | Pending | FeatureStore, scheduling | Existing local rules do not cover recurring jobs. Scheduler, restart recovery, approval and execution history remain. |
| 23 | P5 | AI account manager | Blocked | Accounts, server | Server authorization and revocation contracts required before delegating account access. No accounts enrolled. |
| 24 | P0 | Engineering standards and testing | Testing | HistoryChecks, core tests | Build isolated fixture APKs with -PisolatedChecks. Verify that their package suffix is .checks64 before running HistoryChecks. Remaining live and multi-device checks listed above. |
| 26 | P0 | GitHub and final delivery | In progress | Gradle, Git, release workflow | Aurora Lab 64. Check package, signer and build results, record commits, compare remote main and publish only verified artifacts. Production signing uses the release workflow. |

## Reference review

Compared the supplied photo references with the composer, group member picker, chat replies, unread divider, gallery, status activity, long captions, notification actions, sticker tray and call controls. A separate local reference archive is excluded from this project. No real conversations or media are test fixtures.

## Verification of individual changes on 20 December 2026

| Change | State | Evidence |
|---|---|---|
| Native core | Verified | 81 offline tests passed, one live test ignored. Three Android ABIs built. |
| Android isolated fixture suite | Verified | 119 passing results and instrumentation code −1 on the Samsung SM-S947U. The fixture package was unlinked and removed after testing. |
| Refresh | Verified | safeRefresh retained the fixture sentinel. Real crash recovery remains to test. |
| Reading and editing | Verified | unreadSuffix, editedLabels, native partial read regression and history tests passed. |
| Mention parsing | Verified | groupMentions and native roster validation passed. Peer delivery remains to test. |
| Sticker library | Verified | stickerRemoval and stickerDuplicates passed, including manual resave after removal. |
| Guest memory | Verified | guestHistory tested account isolation, history limits, prompt context and removal against the encrypted store. |
| Media and fonts | Verified | mirror, editedPhoto, editedVideo, videoCompatibility and bundledFonts passed. |
| Status data | Verified | statusActivity, statusOldestFirst, statusQuote, statusPrivacy, statusQueue and retainedScope passed using fixtures. |
| Device update | Testing | Lab APK has the same application ID and signing certificate as installed build 63. The active app was left unchanged. |

These are targeted results. A complete live-device acceptance pass with linked accounts, multiple screen sizes and two peers is still outstanding.
