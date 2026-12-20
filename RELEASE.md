# EXWA 0.3.28 — Prismwave

**Choose the package already on your phone.** Use `exwa-0.3.28.apk` for `app.orubus.exwa` or `exwa2-0.3.28.apk` for `app.orubus.whatsapp`. Lab uses a separate app ID and signing identity. Keep it installed to preserve its accounts.

## In this update

- **Documents** in chat details now searches file names and captions, even when photo previews are disabled. Open PDFs, photos and text in the app, or preview the text of supported Office files. Download saves the original.
- **Movable text and stickers** use one finger for positioning and two for scaling and rotation. Forwarding preserves attachment metadata and lets you retry only failed destinations.
- **Liquid Glass** gains darker tinted panels, touch feedback, refracted controls and variable type weights. Older devices use blur or tinted surfaces according to support.
- **Status and reading position** now handle updated reactions, linked identities, and unread bookmarks far back in a conversation. The inbox prioritizes the first ten cached chats.
- **Incoming calls** have review and decline actions, updated status and improved audio routing. Protected photo, video and voice handling includes interruption cleanup and clearer error states.
- **Automations** support draft review, exact contacts, local time windows, attachment conditions and unread labels. Orubus can draft a rule for approval.

## Known limits

Calls still require compatible EXWA peers. An end-to-end call between two phones remains unverified. Direct AI voice and Read Aloud remain unavailable following a provider session rejection. Media the sender or service does not expose to a linked client stays unavailable. See the [section-by-section audit](https://github.com/orubus-dev/exwhatsapp/blob/v0.3.28/PRISMWAVE.md) for test coverage and open items.
