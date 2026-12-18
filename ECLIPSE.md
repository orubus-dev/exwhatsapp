# exwa 0.3.1.2 · Eclipse

Android version code 34. Lab uses the separate package `app.orubus.exwa.debug`. Keep that app installed and update it with the same signer. Clearing storage, revoking a linked device or signing out can require a fresh link.

## Getting around

- **Chats, Updates, Communities and Calls** share the floating dock. The separate button opens Orubus AI. In Settings → Customize exwa, choose visible tabs, labels, motion and tools.
- Use **Settings → Switch account → Add account** or tap **Accounts** on the linking screen. Up to three slots have separate sessions, databases, drafts, files and notification routing. Choose an existing account to switch back. Each new number requires WhatsApp approval once. A slot with retained history stays tied to its original number.
- The relay temporarily receives session keys and readable history during linking. Only link your own account on a trusted relay. After the initial claim, the relay keeps an encrypted retry copy for up to five minutes. Lab confirms import to erase that copy early. Reopen the same slot if a download is interrupted. Previously consumed handoffs cannot be recovered. This build does not guarantee that WhatsApp will transfer a complete archive.

## Privacy Hub

- **Hide online presence** asks this companion to appear unavailable. **No blue ticks** keeps incoming chat reads local. Delivery, read and played receipts that other people share can still update your outgoing messages.
- **Inactive delivery receipts** acknowledges new traffic in inactive mode. WhatsApp controls delivery indicators. Another device can acknowledge delivery, advertise presence or send a read receipt. Replies reveal activity.
- **Ghost mode** combines inactive receipts with hidden presence, reads, plays, typing, recording and status views. Turn it off to use individual settings.
- **Contact activity** requests presence only for a current direct conversation. The header shows the online or last-seen information WhatsApp shares. Missing or denied timestamps stay blank. The app clears stale activity instead of inferring when someone left.
- **Anti-delete** preserves received text and ordinary attachment details when a remote deletion arrives. A kept message has a label. Local deletion remains available. A download may fail if a file expired, never arrived or exceeds the supported size.
- Long-press a message and choose **Save permanent copy to Files**. Open an ordinary image or video for **Download**. Voice notes have **Download audio**. Exported copies live outside exwa, so app locks and chat deletion cannot protect or remove them. The Android file picker controls the destination. Export is toggleable in Customize exwa. View-once items are excluded.

## Direct exwa calls

Choose a direct contact in Calls or tap the voice or video icon in a conversation. Review the prompt and allow the microphone and, for video, camera. The recipient opens the alert and taps **Answer** in exwa. Keep the call in the foreground. Use headphones, speaker, mute, camera controls and End call as needed.

Both people need compatible exwa builds. These calls use WebRTC between devices. Setup travels in chat messages which may also appear in regular WhatsApp. The peer and Google STUN can see network addresses. There is no TURN relay, so some networks cannot connect. Only accept calls you trust. A call originating in regular WhatsApp still requires that app to answer.

## Verification and limitations

The offline Rust suite covers receipt routing, hidden timestamps, message retention, sender identity, session repair and sending. The Android suite uses synthetic history and two WebRTC peers with generated video and emulator audio. It checks inbound RTP, decoded frames, notification handling, privacy filters, file bytes and the local engine handshake. A synthetic loopback does not establish live cross-network compatibility.

See [Prism](PRISM.md) for the earlier media studio, transcription, polls, AI and automation features. Account-wide controls, view-once downloads, native WhatsApp calling, call recording, unattended status publishing, the marketplace and AI-generated stickers are outside this build. Signed GitHub artifacts and the locally signed Lab APK are separate installations.
