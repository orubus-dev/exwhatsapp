# EXWA 0.3.27 — Tide

**Choose the update that matches your installed app.** Use `exwa-0.3.27.apk` for `app.orubus.exwa` or `exwa2-0.3.27.apk` for `app.orubus.whatsapp`. Lab installations use a separate signing identity and package. Keep Lab installed to preserve its accounts.

## In this release

- **Faster inbox.** The first ten local conversations load independently of phone contact matching and network sync. Layout-specific placeholders cover empty caches during loading.
- **Send once.** Long-press Send on a plain text draft to preview a view-once **photo of the text**. Long-press Send on a recorded chat voice note and confirm to send it as listen-once audio. Verify recipient support before using sensitive material.
- **Status.** Tap the eye on a post, then open its menu to filter views, likes, other reactions or replies. Counts reflect reported activity. A reaction alone does not create a view receipt.
- **Liquid Glass.** The dock and overlays show the moving backdrop, with blur, touch highlights and lens distortion on Android 13 and later. Android 12 uses blur. Older devices use a fallback.
- **Orubus.** Streamed replies, a stop control, copyable code blocks and opt-in encrypted conversation history. Hold a prompt or answer for copy, selection and sharing. The plus opens image creation, photo questions and file tools. The mic dictates a draft. The waveform opens the voice controls. **Live voice and Read Aloud are currently unavailable.** The provider rejected session setup with HTTP 400.
- **Automations.** One-time scheduled text messages require a selected direct chat and confirmation. EXWA checks the block list before sending and expires delayed sends after an hour. Review delivery in the chat. Manage eligible account permissions in AI account access.
- **New contacts.** Check one number before saving. If the server confirms a primary device, EXWA can open the conversation after the phone saves the contact.
- **Calls.** EXWA peers have an ongoing-call notification with End, background audio support when permitted, camera pause, and safer permission and renderer cleanup.

## Compatibility and privacy

Calls require two compatible EXWA clients. This release cannot place personal WhatsApp calls. Two-phone audio and recipient behavior for the new one-use formats are unverified. This build does not provide an official Meta AI service. See the [development checklist](https://github.com/orubus-dev/exwhatsapp/blob/v0.3.27/DEVELOPMENT_CHECKLIST.md) and [implementation audit](https://github.com/orubus-dev/exwhatsapp/blob/v0.3.27/IMPLEMENTATION_AUDIT.md) for the remaining acceptance checks.

The linking relay temporarily processes session credentials and readable history. Only link your own accounts. Direct calls use WebRTC. Setup messages may appear in WhatsApp, and the other participant and the STUN service can see your network address.

[Previous release notes](https://github.com/orubus-dev/exwhatsapp/blob/812965eb869eafb1ac25df775e0d3a62f246c13b/RELEASE.md)
