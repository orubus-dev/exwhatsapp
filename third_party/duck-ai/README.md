# Orubus voice integration

The Android module consumes `app/libs/duckai-0.2.0-orubus.aar`. The upstream MIT license is included. The fork replaces the operating-system synthesis loop with signaling for a WebRTC session. ExWA owns the audio tracks, permission request, routing, state and teardown. The SDK limits signaling to the provider origin and rejects redirects. It does not treat text responses as audio.

## Rebuild

Use a clean checkout of [orubus-dev/duck-ai-plugin](https://github.com/orubus-dev/duck-ai-plugin/tree/5c5b66ba6870f532d8e293335917b80b8dab2aad) at `5c5b66ba6870f532d8e293335917b80b8dab2aad`. With EXWA set to the app repository path and Android SDK and Gradle available, run these commands from the plugin checkout.

```sh
git apply "$EXWA/third_party/duck-ai/voice.patch"
cp "$EXWA/third_party/duck-ai/VoiceChat.kt" duckai/src/main/java/com/orubus/duckai/
gradle :duckai:assembleRelease :duckai:testReleaseUnitTest
cp duckai/build/outputs/aar/duckai-release.aar "$EXWA/app/libs/duckai-0.2.0-orubus.aar"
```

## Verification

The plugin tests cover the upstream library. ExWA adds relay parsing and transcript tests. Its isolated instrumentation supports `-e orubus voice` for audio negotiation and incoming energy, `-e orubus synthetic` for the complete provider check and `-e orubus studio` for unlinked UI checks. Live tests use provider quota. A silent test does not verify a real microphone or speaker.
