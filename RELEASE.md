# EXWA 0.3.29 — Sonar

**Choose the package already on your phone.** Use `exwa-0.3.29.apk` for `app.orubus.exwa` or `exwa2-0.3.29.apk` for `app.orubus.whatsapp`. Lab uses a separate package and signing identity. Keep it installed to preserve its accounts.

## In this update

- Start an experimental one-to-one voice or video call from a linked account. An EXWA invitation is still available separately. A failed native call never sends a text invitation automatically.
- Tap the small rounded video tile to switch views. Video calls keep the screen awake, pause the camera when you leave, and let you resume it when you return. The encoder adjusts quality up to 720p where supported.
- Talk with Orubus using live Duck.ai audio or listen to a reply using Read Aloud. Voice history is optional and can include up to six text exchanges. Read Aloud keeps the microphone off.
- Create a group, community or channel from New chat. Review participants, account and visibility before submitting.
- Preview captioned media, edit supported animated WebP stickers and use profile photo actions when the full image is available.
- Recover local automation settings from up to three encrypted snapshots. Restored items stay paused. Older rules with no verifiable account owner stay inactive.
- Fixed retained status selection and retry behavior, protected-photo panning and call cleanup.

## Known limits

The calling integration uses a third-party client library. One successful phone pair does not establish universal compatibility. Group calls, Opus-only peers, Meta AI messages and server-hosted automations are outside this build. Provider availability and limits can affect voice. See the [acceptance report](https://github.com/orubus-dev/exwhatsapp/blob/v0.3.29/SONAR.md).
