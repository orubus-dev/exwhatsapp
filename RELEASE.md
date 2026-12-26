# EXWA 0.3.41 — Continuity

- Checkpoint incoming history before acknowledging it. Retry recent history after a partial handoff or extended disconnect.
- Look for original WhatsApp records behind gaps in locally recovered chats when a later original message is available. Requests use your own linked phone and are rate limited.
- Recover supported voice notes, pictures, video and files from direct WhatsApp chat exports with media. Choose Media only for a chat whose text was already restored.
- Replace matching local copies with original records when sync supplies them. Keep recovered audio and pictures when the file digest matches.

Install over your current EXWA package. Keep your primary WhatsApp history. Availability depends on what the primary phone returns. Exports can omit media and lack original message IDs. Recovery handles the last 30 days of supported exports, up to 128 MiB per file and 640 MiB per package.
