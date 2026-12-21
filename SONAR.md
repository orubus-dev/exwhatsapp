# EXWA 0.3.29 · Sonar

This review follows sections 2–23 of the development brief. It covers EXWA for Android. Automated tests use isolated synthetic accounts. Live calling tests used a separate WhatsApp phone with permission. No test recorded audio or video.

## How to try this build

- Open a one-to-one chat, select the phone or camera and review the WhatsApp call confirmation. Voice and video use the linked account. An optional EXWA invitation is a separate choice.
- On a video call, use **Flip** to change cameras and **Rotate view** to adjust the incoming picture. Tap the rounded thumbnail to swap the large and small views. Leaving the app pauses the camera. Tap **Resume video** when you return.
- Open Orubus and use the voice button. Wait for Listening. Sharing recent text is optional. Read Aloud runs without the microphone.
- Under Automations, review any recovered rules before enabling them. Restores start paused and older rules without a verified account owner remain inactive.

- Open a conversation, tap the name and choose **Documents**. Search by filename or caption. Tap a file to load it. PDFs support scrolling between pages, pinching, panning and double-tapping to zoom. Download saves the original attachment. Lists omit deleted and single-use files.
- Open the media editor and add text. Drag it with one finger, use two fingers to resize or turn it, or tap the layer to edit it again. The export uses the same layout as the editor.
- Choose Liquid Glass under Appearance and use dark mode. Scroll a conversation behind the floating controls. Android 13 and later can show refraction. Android 12 uses blur. Older versions use a tinted fallback.
- For a saved automatic reply rule, turn on **Review before sending**. An eligible new match will offer a draft. Tap **Edit draft**, change the text and press Send yourself. Dismiss removes the suggestion. New rules default to review. Existing automatic rules keep their setting.
- Under **Automations**, try a local message rule for documents or a time window such as 22:00–07:00. Review any AI-proposed action before enabling it.

## Scope and acceptance checklist

| Section | Implemented in the source | Still to verify or implement |
|---|---|---|
| 2 · Status | Eye control, per-post reports, reactions, replies, thumbnails, text expansion, oldest-first navigation, resumable viewing and retained-item actions with failed-item retry. Refreshed likes, unlikes and viewer aliases use current local records. | Confirm real receiving-client like behavior, expiration and privacy combinations. Counts only reflect incoming events. |
| 3 · Edits | Global and chat-level Edited visibility, retained edit versions and stable reply IDs. | Confirm synchronization on multiple linked clients. A local display preference cannot remove a remote label. |
| 4 · Recovery | Non-destructive refresh, crash report tools and loop guard. | Verify a controlled process failure during reconnection with two non-production accounts. |
| 5 · Chat and documents | Composer controls, voice replies, quotes, voice interruption handling, captioned document decoding and searchable file history independent of the photo gallery. PDF pages, image zoom, supported local clips, text and bounded ZIP or Office previews. | Office previews extract text without original page layout. Legacy or password-protected files can require another reader. Verify each keyboard layout and long recordings on more devices. |
| 6 · Reading position | Direct database lookup of a bookmark with first unread fallback, timestamp ties and incremental loading toward newer messages. | Verify arrival and deletion races during scrolling on a live account. |
| 7 · Presence | Online, last seen, typing and recording where exposed. Reconnect renews subscriptions. | Transport and privacy settings limit availability. No inferred sending-media events. |
| 8 · Calls | One-to-one native linked-account voice and H.264 video, two-way microphone and speaker, incoming controls, missed calls, history, safe release, local camera rotation, picture loss recovery and camera pause. Separate EXWA invites use WebRTC. | MLow audio and H.264 only. No group calls or Opus-only peers. Incoming call acceptance, Bluetooth transfers, weak networks, different devices and long sessions require more live tests. |
| 9 · Visuals | Refracted navigation, floating surfaces, popups, darker translucent Orubus controls, touch-responsive highlights and Material fallback. | Verify older Android devices, reduced motion, high text scaling and long-session performance. |
| 10 · Type | Ten variable font families, explicit weights, preview and separate message choice. | Check fallback per script and layout at maximum size. |
| 11 · Editors | Shared crop, rotation, drawing, brushes, text and sticker transforms, alignment, video trim and audio controls. Preview supports captioned batches. | Full export testing for codecs, orientations and long videos is outstanding. Platform music and interactive stickers are limited. |
| 12 · Single use | Single-use image, video and voice handlers validate type, support protected photo zoom and pan, and clean up after interruption. | Real incoming attachments need further testing. Unavailable payloads and sender restrictions remain in effect. |
| 13 · Startup | Account-local cached rows, first-ten read before the full query, retries, route-specific loading placeholders and cached call history. | The fixture timing measures a query. Actual startup and large-account performance need separate measurements. |
| 14 · Notifications | Per-conversation identity within each account, grouping, contact and group attribution, bounded portraits, redaction, inline actions and handling for late replies. | Check lock-screen policies on different Android versions. |
| 15 · Forwarding | Dedicated audience screen with filters, multiple selections, previews, preserved attachment names and captions, and retries for failed pairs. | Confirm large mixed batches across recipients and network transitions. |
| 16 · Contacts | Country codes, registration checks, Android contact storage flow and confirmed navigation. Creation requests for groups, communities and channels require explicit confirmation and report uncertain results without automatic retries. | No production contacts or groups were created during testing. Service permissions and live response formats require verification. |
| 17 · Mentions and profiles | Group aliases, highlighted mentions and direct chats from participant names. Full profile pictures can be saved, forwarded or turned into stickers when accessible. | Unknown authors and unavailable full-resolution images remain limited by the source. |
| 18 · Stickers | Anchored sticker actions, packs, favorites, separate device removal, batch selection and retries. Supported animated WebP edits retain animation. Still conversion requires approval. | Check unusual animation encodings and synced-only stickers across clients. |
| 19 · Meta AI | Explicit unsupported feedback in bot conversations. | No verified Meta AI send transport. |
| 20 · Orubus | Native Orubus conversation UI, plugin text, generation and vision paths, saved threads, prompt menus, Duck.ai voice and Read Aloud. The session request uses JSON and audio plays over WebRTC. No phone voice synthesis or bundled voice model. | Live voice was confirmed. Long conversations, interruptions and provider limits need wider testing. Voice and optional text context are sent to the remote provider when enabled. |
| 21 · Extensions | Bounded local workflow engine with permitted triggers and actions, review, logs, account binding and revocation. | No unrestricted code execution or general extension hosting. Theme and action support is bounded by the application. |
| 22 · Automation | Reminders, repeated schedules, multi-step local rules, conditions, event matching, labels, themes, history, reviewed natural-language proposals and three encrypted recovery snapshots. | Recovery omits private message jobs and credentials. Android can delay local jobs. No server scheduler or complete device backup. |
| 23 · Account access | Per-account local permissions, revocation, approved template processing, reviewable drafts and activity history. | The available server handles pairing. No hosted management worker is connected. Rules run locally. |

## Test evidence

- Lab 0.3.29 uses version code 69. Both account markers matched before and after the in-place installation. Both databases were nonempty.
- Native tests passed 94 checks. One integration check was ignored. The Android native libraries built for arm64-v8a, armeabi-v7a and x86_64.
- The Android debug and test packages compiled. Lint reported 0 errors and 60 warnings. Gradle found no JVM unit-test sources.
- The isolated Samsung suite passed 155 checks, including a synthetic corner pattern in both 480 × 640 and 720 × 1280 sent through the GPU, H.264 encoder and decoder. A separate local peer test negotiated audio and passed synthetic video.
- The glass surface check measured a contrast change from 255 to 3 under blur, with a rim difference of 406. This is a fixture measurement.
- A live WhatsApp voice call had clear audio in both directions, confirmed by the tester. The first video test showed inversion and pixelation. After the orientation and reference-frame changes, a second carried 194 incoming and 120 outgoing video frames at the last sample. The tester confirmed corrected orientation and reported residual pixelation. The camera paused when the app left the foreground. The subsequent update keeps the screen awake while visible and adds a camera resume button.
- The updated encoder checks supported portrait sizes, uses up to 720p and adjusts bitrate and frame pacing using retransmission counters and queue pressure. In the final two-phone test, Samsung reported 720 × 1280 and an encoder rate that climbed from 840 kbps to 1.8 Mbps. Both thumbnail swaps completed and frame counters continued rising. The tester confirmed clear video at both ends. The peer controls incoming resolution. More network and device combinations remain untested.
- The isolated UI run verified the document screen, conversation views, text long press, image generation animation and both thumbnail swaps without recreating either tile. Earlier interrupted screenshot attempts failed and were rerun successfully. The final layout adjustment moves the same thumbnail offset into the placement pass.
- Live Duck.ai tests received audio for voice, contextual voice and Read Aloud. The first microphone-enabled session closed because an already enabled track was treated as a failure. After correcting the state check, the tester heard a clear spoken reply.
