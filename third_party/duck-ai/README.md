# Orubus AI on Duck AI 0.5.0

The app embeds the Android SDK from [orubus-dev/duck-ai-plugin v0.5.0](https://github.com/orubus-dev/duck-ai-plugin/tree/83c5bc56a1f1d5934fdbca3d9590f77eaee07f93) with the integration patch in this folder. The SDK, including VoiceChat, VoiceEvents, text, vision, search and image generation, is packaged in a single AAR. The packaged AAR has SHA-256 `a51e23e780b21d936bfe826ea69d19cada2ee51418adf86772fc0d01ba2cb4b6`. The MIT license is included in the app. The separate server project is not required by the Android client.

## Voice

Orubus calls DuckAi.voiceChat(session).start(). The SDK acquires TURN relays and exchanges an SDP offer with the voice service. It owns the WebRTC audio tracks, the locally created control channel and the live connection. The app handles microphone permission, Bluetooth and speaker selection, optional context, interruptions and transcript storage. The app shows Listening once the data channel opens. Audio energy is measured from inbound RTP. A channel opening alone does not verify speech.

The app passes one of four voice IDs. The upstream service can fall back to a session without context or persona if it rejects those options. Live calls use the provider audio stream. Read Aloud disables recording and excludes conversation history. Only an explicit alternative reader selection uses Microsoft Speech.

The integration shares the app's WebRTC library, avoids storing a second transcript in the SDK and accepts both common SSE data prefixes. EXWA disables network rotation, source spoofing and redirect following. Provider limits and errors are surfaced to the caller.

## Rebuild

Run from the EXWA root with JDK 17, Android SDK 35 and Gradle 8.11.1. The plugin checkout needs repository access.

```sh
set -eu
root="$PWD"
tmp="$(mktemp -d)"
git clone https://github.com/orubus-dev/duck-ai-plugin.git "$tmp/sdk"
cd "$tmp/sdk"
git checkout --detach 83c5bc56a1f1d5934fdbca3d9590f77eaee07f93
git apply "$root/third_party/duck-ai/exwa-0.5.0.patch"
gradle :duckai:assembleRelease :duckai:testReleaseUnitTest --tests '*VoiceEventsTest' --tests '*VisionTest' --tests '*DuckSseTest' --tests '*ContextBuilderTest' --tests '*DuckModelsTest' --tests '*StoreTest' --tests '*DuckMessagesTest' --tests '*DuckSearchTest' --tests '*SoulTest' --tests '*AgentTest' --tests '*DuckInstanceTest'
cp duckai/build/outputs/aar/duckai-release.aar "$root/app/libs/duckai-0.5.0-orubus.aar"
```

The isolated Android test app takes instrumentation arguments `-e orubus voice`, `-e orubus read` or `-e orubus synthetic`. These tests use synthetic inputs with capture and playout disabled. They may consume provider quota. Use a separate consented microphone and speaker check to confirm live conversation quality.
