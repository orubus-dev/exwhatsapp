# EXWA 0.3.28 · Prismwave

This review follows sections 2–23 of the development brief. It covers EXWA for Android. The Samsung test app uses synthetic accounts, files and messages so that its test actions cannot edit linked chats. A successful test of parsing, rendering or negotiation does not establish delivery to another person.

## How to try this build

- Open a conversation, tap the name and choose **Documents**. Search by filename or caption. Tap a file to load it. PDFs support scrolling between pages, pinching, panning and double-tapping to zoom. Download saves the original attachment. Lists omit deleted and single-use files.
- Open the media editor and add text. Drag it with one finger, use two fingers to resize or turn it, or tap the layer to edit it again. The export uses the same layout as the editor.
- Choose Liquid Glass under Appearance and use dark mode. Scroll a conversation behind the floating controls. Android 13 and later can show refraction. Android 12 uses blur. Older versions use a tinted fallback.
- For a saved automatic reply rule, turn on **Review before sending**. An eligible new match will offer a draft. Tap **Edit draft**, change the text and press Send yourself. Dismiss removes the suggestion. New rules default to review. Existing automatic rules keep their setting.
- Under **Automations**, try a local message rule for documents or a time window such as 22:00–07:00. Review any AI-proposed action before enabling it.

## Scope and acceptance checklist

| Section | Implemented in the source | Still to verify or implement |
|---|---|---|
| 2 · Status | Eye control, per-post reports, reactions, replies, thumbnails, text expansion, oldest-first navigation, resumable viewing and retained-item actions. Refreshed likes, unlikes and viewer aliases use current local records. | Confirm real receiving-client like behavior, expiration and privacy combinations. Counts only reflect incoming events. |
| 3 · Edits | Global and chat-level Edited visibility, retained edit versions and stable reply IDs. | Confirm synchronization on multiple linked clients. A local display preference cannot remove a remote label. |
| 4 · Recovery | Non-destructive refresh, crash report tools and loop guard. | Verify a controlled process failure during reconnection with two non-production accounts. |
| 5 · Chat and documents | Composer controls, voice replies, quotes, voice interruption handling, captioned document decoding and searchable file history independent of the photo gallery. PDF pages, image zoom, supported local clips, text and bounded ZIP or Office previews. | Office previews extract text without original page layout. Legacy or password-protected files can require another reader. Verify each keyboard layout and long recordings on more devices. |
| 6 · Reading position | Direct database lookup of a bookmark with first unread fallback, timestamp ties and incremental loading toward newer messages. | Verify arrival and deletion races during scrolling on a live account. |
| 7 · Presence | Online, last seen, typing and recording where exposed. Reconnect renews subscriptions. | Transport and privacy settings limit availability. No inferred sending-media events. |
| 8 · Calls | EXWA peer signaling, incoming review and decline, active-call controls, route handling, microphone and camera lifecycle, timeout and missed-call records. | Two physical phones, audible audio, Bluetooth handoff, network loss and background calls need end-to-end testing. Personal WhatsApp calls remain unavailable. |
| 9 · Visuals | Refracted navigation, floating surfaces, popups, darker translucent Orubus controls, touch-responsive highlights and Material fallback. | Verify older Android devices, reduced motion, high text scaling and long-session performance. |
| 10 · Type | Ten variable font families, explicit weights, preview and separate message choice. | Check fallback per script and layout at maximum size. |
| 11 · Editors | Shared transform controls for text and sticker layers, multiline alignment, crop, rotation, drawing, brushes, video timeline and audio controls. Corrected legacy software mirror transform. | Validate full codec and rotation combinations. Editing an animated sticker creates a still. Interactive platform music and stickers remain limited. |
| 12 · Single use | Protected image, video and voice handlers with type validation, one redemption per open, interruption cleanup and user-visible errors. | Needs actual incoming supported attachments. This does not unlock unavailable content, save restricted copies or enable replay. |
| 13 · Startup | Account-local cached rows, first-ten read before the full query, retries, route-specific loading placeholders and cached call history. | The fixture timing measures a query. Actual startup and large-account performance need separate measurements. |
| 14 · Notifications | Per-conversation identity within each account, grouping, contact and group attribution, bounded portraits, redaction, inline actions and handling for late replies. | Check lock-screen policies on different Android versions. |
| 15 · Forwarding | Dedicated audience screen with filters, multiple selections, previews, preserved attachment names and captions, and retries for failed pairs. | Confirm large mixed batches across recipients and network transitions. |
| 16 · Contacts | Searchable calling codes, registration check, Android contact handoff, storage selection and navigation after a confirmed save. | Actual account writes require device access and an eligible contact. Group, community and channel creation still need transport operations. |
| 17 · Mentions and profiles | Known group aliases, highlighted mentions, participant taps and direct chat from group details. | Unknown authors cannot be reliably named. Some profile photo actions still differ by entry point. |
| 18 · Stickers | Anchored actions, pack and favorite handling, separate device removal, selection and selective retries. | Confirm synced-only and animated cases on another account. |
| 19 · Meta AI | Explicit unsupported feedback in bot conversations. | No verified Meta AI send transport. |
| 20 · Orubus | Native plugin chat, images, vision, opt-in saved threads, message menus and remote voice signaling. | The provider rejected direct voice session creation with HTTP 400. Neither live voice nor Read Aloud is verified. No phone synthesis fallback. |
| 21 · Extensions | Restricted local rules with allowed fields, triggers, actions, size limits, logs and user approval. No executable model code. | General extension hosting and custom modules remain open. |
| 22 · Automation | Timed messages, reminders, repeat schedules, themes, new media and local-hour conditions, labels, event rule editing and deletion, and reviewed Orubus rule proposals. | No arbitrary cron commands, general backup orchestration or server scheduler. Android may delay local alarms. |
| 23 · Account access | Per-account grant and revocation, rules, approved template rewriting, audit history, optional draft review and removal on revocation. | General server management, conversation-wide summaries and server scheduling remain open. No broad background upload of private conversations. |

## Test evidence

- Android Lab 0.3.28, version code 68. Debug compilation and packaging passed. Android lint reported 0 errors and 60 warnings. The Gradle unit-test task had no local JVM tests to run.
- The native suite reported 87 passing tests. One additional integration check was ignored. The native libraries built for arm64-v8a, armeabi-v7a and x86_64.
- Two isolated Samsung runs reported 146 checks each. The last first-ten fixture query took 7 ms. This measurement excludes process launch, live account data and network sync.
- The Samsung display test measured chart contrast of 255 before blur and 3 after blur, with a rim difference of 406. Alert, menu and sheet layouts passed. An earlier chart capture failed while the display was asleep. The test passed on the awake display.
- A separate synthetic visual test checked the document screen, empty and populated Orubus screens, long press, light styling and image-generation state. Explicit window bounds fixed a cropped test capture. Revisited screenshots confirmed the complete composer.
- Local peer audio negotiation, generated video frames, and refusal to start a background microphone service without permission passed. No person was contacted and microphone audio was not recorded.
- A live Orubus voice test received HTTP 400 ERR_BAD_REQUEST at session setup. Two emulator profiles stopped before Android boot on this Mac. Do not treat the fixture tests as proof of audible calls, real view-once delivery, or compatibility with other devices.
