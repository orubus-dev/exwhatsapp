# exwa 0.3.26 — Lucent Lab

- **Voice replies** keep the original sender and message above the voice note. Choose Reply, record, review and send. Replies to an active Status also keep the post reference.
- **Downloads** prepares the EXWA directory at first launch on Android 10 or later. Only explicit exports create public copies.
- **Liquid Glass** extends the shared blur and refraction renderer to menus, alerts, sheets, the floating Orubus menu and chat controls. Material styling remains available. Older Android versions use a frosted fallback.
- **Message cards** show contacts, location details and website domains without requesting a website in the background.
- **Photo tools** include a pixelation brush and a soft blur brush. Review the result before sharing. These effects are visual and should not be used to redact secrets.
- **View once** offers Retry after a download failure. It keeps the one-use limit. Supported photos use orientation-aware decoding on Android 9 and later.
- **Orubus voice** opens the Duck.ai voice interface in EXWA. Start voice chat in the page and grant microphone access for that session. Ending the call or leaving the app closes the session.
- **EXWA calls** handle audio interruptions, mute capture and restore audio routing after hangup. Both people still need compatible EXWA clients in the foreground.

See [development and acceptance checks](DEVELOPMENT_CHECKLIST.md) for test scope and external dependencies.

# exwa 0.3.25.1 — Aurora • Keepsakes

- **Save to device** puts a copy in **My Files → Downloads → EXWA** on Android 10 and later. The confirmation names the destination folder. Android 8 and 9 still ask where to save through Files.
- **One folder for both accounts** keeps photos, videos, documents, audio, voice notes, stickers, Status media, Orubus images and exports in their own subfolders. Existing files stay where they were. These public copies remain on the phone after you delete a chat.
- **Stickers** have a separate Save to device action in the sticker menu and editor. Adding to Favorites or an app pack keeps the sticker inside EXWA.
- **Conversation export** still supports Android sharing. Choose Save export to device for a local JSON copy. Keep it private because it contains readable messages.
- **iOS chat layout** has a full-width unread strip with a frozen count from when you opened the chat, plus outlined header controls. Read tracking continues while you scroll.

# exwa 0.3.25 — Aurora Lab

- **Recovery** — Refresh from Diagnostics to reconnect the active account and redraw the app. This keeps local conversations, preferences, media and account links intact. Review reports before sharing them.
- **Conversations** — Return to the reading position, see the unread boundary and choose when to display Edited labels. In a group, type @ and select a known participant to mention them.
- **Status** — Expand long captions above the reply field, review reactions and views, or select retained text posts for export, forwarding and local removal.
- **Media** — Mirror photos and video, redo an edit or use the highlighter. Newly delivered supported view-once videos use a single-use viewer. Leaving it ends playback.
- **Stickers** — Hold a saved sticker to forward it, manage favorites, select several or remove the saved copy. Removal leaves messages intact.
- **Personalization** — Choose among 14 additional fonts in Appearance and set a separate message font.
- **Orubus** — Talk to the assistant, ask about a photo, generate an image, search the web or import text into an editable draft. You can regenerate the latest text reply. Saving history, sending recent context and adding personal instructions are separate choices. Clearing local history leaves any provider copies unaffected.
- **AI account access** — Review reply permissions in Settings for each linked account. AI-assisted business replies now require explicit authorization. Your saved keywords and templates stay in place. Only the approved reply template is sent to the rewrite service.
- **Automations** — Schedule a reminder, a theme change or both on this phone. Ask Orubus to draft a schedule and review it before saving. Android may delay jobs when idle.

This is a development build. See [the verification ledger](AURORA.md) for limitations, including live calls and provider integrations.

# exwa 0.3.24.5 — Prism

## Status

- Open My status to play your active posts from the first upload. Tap the eye to see replies, views and likes for the current post. Swipe or tap another card to select it. Tap the selected card to play it.
- Replies include a preview. Views are counted from shared read or playback receipts only. A dash means the count is unavailable. The phone can’t recover receipts a previous build discarded.
- Chat replies show the sender, a Status label and the caption or thumbnail when available. A small embedded quote can remain in a reply after the original expires. Opening the post still requires a live, permitted original.
- Choose Close friends to maintain a separate audience for a post. New local posts remember their audience mode. Older posts show the current privacy setting.

## Editing

- Open a photo or video in Status or chat preview. Trim and mute video, crop, rotate, draw, style text, place stickers, add a photo, or choose a soundtrack from your phone. Drag an overlay to move it, pinch to resize and twist to rotate.
- The music library uses songs you select. Star songs, group them by genre or assign a mood. Photos with music become videos. Edited videos are re-encoded. Send an unedited original as a document for byte preservation.
- Location, question, reaction and Add yours labels are visual overlays. Caption names are plain text. They do not create interactive WhatsApp posts, send mention notifications or access a licensed music catalog.
- Android 10 devices with the affected software encoder use a CPU fallback for short compatible clips. This uses JCodec 0.2.5 from Maven Central.

# exwa 0.3.24.4 — Afterglow

## Status and conversations

- Open My status for per-post views, replies and likes. View counts come from shared receipts. Replies are listed even if no view receipt was shared. Earlier viewers may be missing if their receipts were discarded before this upgrade.
- Return to a paused video after a chat or an app switch. The feed remembers your place and separates Viewed updates. Ghost mode keeps progress on this phone. Sending a reply, a like or a reshare is a visible action.
- Tap an available Status quote to see its original. Tap Edited or hold an edited message and choose Edit history. Earlier text is saved locally starting with this build. Deletion clears the history.
- Block or unblock from contact info and manage blocked contacts under Privacy. Changes are confirmed by reading the linked account’s block list.
- Open newly received View Once JPEG photos in a protected viewer when the device receives the media details. The local viewing ticket is consumed once. Old missing photos cannot be recovered.
- Control a voice note above the chat without shifting messages. Collapse it to a single button or stop playback.

## Video

- Check the video and audio tracks, duration and first frame before sending. Move the playback index forward in supported MP4 files. Send dimensions and a preview for ordinary videos.
- Large or incompatible videos can be converted to H.264 and AAC for playback. Use Send original as document for an exact copy. Existing deliveries are unchanged.

# exwa 0.3.24.3 — Daybreak

## Status

- Watch the selected feed in order. Viewing a filtered batch keeps unrelated updates out of autoplay. Returning from the background resumes the current item.
- Hold either side for two seconds to speed up, keep holding for 2.5× and 3×, or drag down to lock the speed. Hold the center to pause.
- Expand and scroll long captions. Reading a caption pauses the video. The reply field stays above the keyboard, including in landscape with larger text.
- The outbox distinguishes a retryable upload from one that needs a replacement file or confirmation.

## Photos and video

- Open Photos to browse mixed media. Hold an item, select more in order, add a caption and review the selection. The iOS layout uses a compact four-column sheet and the ExWhatsApp layout uses a full three-column gallery.
- Preserve zoom and caption position while replying. Rotate to refit a photo. Unplayable video now reports an error and offers recovery when available.

## Conversations

- Use the same group author across replies, notifications and media. Group alerts retain individual authors. Protected contacts with known linked IDs remain private.
- Keep the draft visible with a landscape keyboard and large text. Improve readability over bright media, respect reduced motion and keep the wallpaper steady when opening a conversation.
- Keep the remaining notification available when another conversation alert is dismissed.

## Installation

Install the Lab update over the existing Lab app. Public editions have different package names. Keep the original installation and its data in place.

# exwa 0.3.24.2 — Opaline

Open **You → Appearance** and try three original themes. Keep your ExWhatsApp or iOS layout if you prefer. Your existing selection stays in place.

## Inbox and updates

- Drag Orubus onto a chat to check its name before choosing an action. The menu adapts to large text and scrolls on short displays. Locked chats are excluded.
- The inbox calculates drag targets only while you use Orubus. Swiping, filtering or searching closes an open row.
- Each public edition checks for its own package. The updater shows download size and release notes before downloading. It checks the file size, checksum, signing certificate and application ID before opening Android’s installer.
- Lab stays on its own update path. Network errors now offer a retry.

## Opaline update

- Status posts wake the delivery worker as soon as staging finishes. A reconnect also wakes queued posts. Upload time still depends on connection, file size and the service.
- Tap a quote to find the original message. Hold the quote to open actions on the reply.
- Adjust wallpaper visibility with a live preview. The contact header stays legible over busy backgrounds.
- Changing the Android font scale keeps the conversation open. The chat view uses smaller rendering functions for compatibility with Android 10.

## A change of scene

- **Nocturne** pairs a bioluminescent shoreline with a compact inbox and an expanding tab dock.
- **Golden Hour** brings warm light over the Lagos lagoon, serif titles and an underlined navigation bar.
- **Iris** combines opalescent glass, violet accents and rounded conversation cards.
- Pick a different accent or wallpaper for each signature theme. Customize individual conversations in Chat settings. A personal photo takes precedence.
- Tab changes, media previews and settings use shorter animations. Reduced motion skips these transitions.
- Video previews retry on older Android decoders that return a green frame. The chat reuses recent previews while it is open.

## Chats and media

- **Quick sends.** Text and quoted replies appear before the network round trip. Offline sends wait on the device, in account order. Hold a waiting text to cancel. When confirmation is uncertain, check the conversation before choosing Retry.
- **Classic layouts.** Select ExWhatsApp or iOS WhatsApp under Appearance. The iOS layout puts Plus on the left and the sticker button in the text field. Each layout remembers its own control alignment.
- **Photos and videos.** Preview attachments in the conversation. Tap a photo to open it, double-tap to zoom, or rotate the phone for more room. The viewer can place controls alongside the picture. Send original files as documents when retaining every byte matters.
- **Voice and stickers.** Listen outside the chat, change playback speed up to 3×, and manage saved stickers and local packs. Eligible incoming stickers are saved once.
- **Delivery at a glance.** A clock or receipt appears to the left of your last outgoing message in Chats. Drafts and incoming messages keep their own previews.
- **Contact names.** Group messages, notifications and Status use your saved Android names when contacts permission and a reliable number match are available. Imported names and profile names provide fallbacks. Private alerts still hide the sender.
- **Chat details.** Tap a profile picture to enlarge it. Chat settings now groups local details, privacy, alerts and replies on a full screen. The iOS layout softens scrolling content beneath the header and composer.
- **Notifications.** Reply from a message alert or mute a chat for a preset or custom time.

## Status

- Reopen a watched Status from private, account-specific storage while it is available. Android may reclaim the cache.
- Add another update while an earlier one is uploading. Review pending posts in Updates and manage your audience in Status privacy.
- Hold the left or right side for two seconds to reach 2×. Keep holding for 2.5× and 3×. Drag down to keep the speed across updates. Hold the center to pause.
- More incoming Status formats are recognized. The feed depends on what the service sends to this linked device. A post acknowledgment does not guarantee every intended viewer received it.

## Choose your update

Install the matching package over your existing app. Keep the existing installation and its data.

| Installed app | Signed Android download |
| --- | --- |
| exwa | [exwa-0.3.24.1.apk](https://github.com/orubus-dev/exwhatsapp/releases/download/v0.3.24.1/exwa-0.3.24.1.apk) |
| exwa2 | [exwa2-0.3.24.1.apk](https://github.com/orubus-dev/exwhatsapp/releases/download/v0.3.24.1/exwa2-0.3.24.1.apk) |

Each APK comes with a SHA-256 checksum. **Lab users should keep Lab installed.** These two packages have separate app identities and cannot inherit Lab’s linked sessions.

## Limits and privacy

Direct calls require compatible exwa peers. Standard WhatsApp calling, group calls and full sticker-pack mirroring remain unavailable. Linked devices and the service can affect the receipts other people see. Avoid relying on view-once behavior for sensitive media until you have confirmed how the receiving client handles it.

The linking relay temporarily processes session credentials and readable history. Only link your own accounts. Direct calls use WebRTC. Setup messages may appear in WhatsApp, and the other participant and the STUN service can see your network address.
