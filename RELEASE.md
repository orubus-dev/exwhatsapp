# exwa 0.3.1.2 — Eclipse

Switch between up to three WhatsApp accounts without signing out. Each account keeps its own chats, drafts, settings and connection. Open **Settings → Switch account → Add account** to link another number. On the linking screen, tap **Accounts**.

This release brings together the changes since v0.2.5.4, including the latest fixes for interrupted linking and repeat deliveries.

## What's new

- **Voice and video calls inside exwa.** Open a direct chat or the Calls tab. Both people need a compatible exwa build. Keep exwa open during the call. You can mute, switch cameras, turn video off and change audio output.
- **A customizable glass dock.** Chats, Updates, Communities and Calls share one bar. Orubus AI has a separate shortcut. Choose visible tabs, labels, motion, colors, wallpapers, bubbles and launcher icons under **Settings → Customize exwa**.
- **Privacy controls.** Ghost mode combines hidden presence, typing, recording, read and played receipts, anonymous status viewing and inactive delivery receipts. Adjust them individually in **Settings → Privacy**. Direct chat headers show online or last-seen information when shared.
- **Chat tools.** Swipe to reply, copy part of a message, pin messages, organize collections, set reminders and undo a local deletion. Groups can run simple polls by quoting the poll and replying with a number.
- **Media and voice notes.** Download ordinary attachments from the viewer or long-press a message to save a permanent copy. Export a conversation's available media as a ZIP, transcribe supported English voice notes offline, compress videos and create photo collages.
- **Orubus AI and quick replies.** Ask for translations, summaries and suggested replies. Review prompts before sending them to Orubus. Set up keyword replies for individual chats or groups.

## What we fixed

- **Linking interrupted during import.** Reopen the same account on the same installation within five minutes to resume a supported transfer. The relay erases the encrypted retry copy after confirmation or expiry. Older consumed transfers may still need a new code.
- **Messages missing on linked devices.** Direct sends include separate encrypted copies for your devices and the recipient's devices. Group sends also distribute the keys needed by participants. Sending, edits, reactions and delete-for-everyone actions now wait for acknowledgment.
- **History and live sync.** Labelling a repeat delivery as a duplicate now checks the chat and sender. Status delivery is acknowledged separately from viewing. Startup can continue when the network version check stalls.
- **Contacts and voice playback.** Saved numbers, verified identity pairs and profile photos improve chat and group labels. Missing numbers stay unassigned. Voice recordings are checked and repackaged for compatible playback.
- **Deleted attachments.** Anti-delete keeps eligible incoming text and attachment details on this device. Save a copy before a file becomes unavailable. View-once content is excluded.

## Before you update

Choose the APK that matches your installed app. Install it over the existing copy to keep local data.

| Installed app | Download |
| --- | --- |
| exwa | [exwa-0.3.1.2.apk](https://github.com/orubus-dev/exwhatsapp/releases/download/v0.3.1.2/exwa-0.3.1.2.apk) |
| exwa2 | [exwa2-0.3.1.2.apk](https://github.com/orubus-dev/exwhatsapp/releases/download/v0.3.1.2/exwa2-0.3.1.2.apk) |

Each APK has a matching SHA-256 file below. **Lab users should keep Lab installed.** These signed packages have separate app identities and cannot inherit Lab's linked sessions.

The linking relay temporarily processes session credentials and readable chat history. Only link your own account. WhatsApp controls how much history is transferred. Other linked devices can still report presence, deliveries or reads, so one tick is never guaranteed.

Direct exwa calls use WebRTC. Setup messages may appear in WhatsApp, and the other caller and Google's STUN service can see your network address. Some networks prevent direct connections. Calls originating in regular WhatsApp still require WhatsApp to answer.
