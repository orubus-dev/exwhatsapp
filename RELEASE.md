# EXWA 0.3.30 — Sonar

**Choose the package already on your phone.** Use `exwa-0.3.30.apk` for `app.orubus.exwa` or `exwa2-0.3.30.apk` for `app.orubus.whatsapp`. Lab uses a separate package and signing identity. Keep it installed to preserve its accounts.

## In this update

- Adjust glass contrast, saturation and reflections to the colors moving behind each control. Correct the cyan edges on light glass and keep attachment and sticker panels behind their controls. Menus have continuous corners in both appearance modes. Cached panels cannot reference their own backdrop.
- Use the camera inside chats and Status. Switch cameras, capture a photo or record a clip with effects. Video notes are round-framed MP4s. Removing unused MP4 padding can reduce upload size without changing the video. Compatibility conversion can still lower quality. Use **Original as document** to preserve file bytes.
- Pick a photo under **Appearance → Chat wallpaper → Select from gallery**.
- Browse Documents across eligible chats. Zoom into supported pages, images and videos or enlarge text. Use **Open with** for specialist file types. Office previews may omit layout.
- Orubus uses the app palette, accent and selected controls. Type “Generate an image of …” or select **+ → Create image**. Orubus shows in-progress previews when available and keeps your draft on failure. Voice checks for a remote audio track before it shows Listening.
- Start an experimental one-to-one voice or video call from a linked account. An EXWA invitation is still available separately. A failed native call never sends a text invitation automatically.
- Tap the small rounded video tile to switch views. Video calls keep the screen awake, pause the camera when you leave, and let you resume it when you return. Choose Data saver (480p), HD (720p) or Full HD (1080p) from Calls. These are upper bounds on outgoing video. The phone and network determine actual quality. Incoming calls have an in-app banner and an expanded answer screen.
- Talk with Orubus using live audio or listen to a reply using Read Aloud. Voice history is optional and can include up to six text exchanges. Read Aloud keeps the microphone off.
- Create a group, community or channel from New chat. Review participants, account and visibility before submitting.
- Preview captioned media, edit supported animated WebP stickers and use profile photo actions when the full image is available.
- Recover local automation settings from up to three encrypted snapshots. Restored items stay paused. Older rules with no verifiable account owner stay inactive.
- Fixed retained status selection and retry behavior, protected-photo panning and call cleanup.

## Known limits

The calling integration uses a third-party client library. One successful phone pair does not establish universal compatibility. Group calls, Opus-only peers, Meta AI messages and server-hosted automations are outside this build. Provider availability and limits can affect voice. See the [acceptance report](https://github.com/orubus-dev/exwhatsapp/blob/v0.3.30/SONAR.md).
