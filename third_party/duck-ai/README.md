# Orubus voice integration

The Android module consumes `app/libs/duckai-0.2.0-orubus.aar`. The upstream MIT license is included. The fork replaces the operating-system synthesis loop with signaling for a WebRTC session. ExWA owns the audio tracks, permission request, routing, state and teardown. The SDK limits signaling to the provider origin and rejects redirects. It does not treat text responses as audio. Voice requests use the same session lifetime as text. The image parser accepts event streams with or without a space after the data prefix. Quota errors and completed image responses without a picture are reported to the caller without resubmitting the prompt.

The app layer also compiles the MIT-licensed [VoiceEvents.kt from upstream 0.5.0](https://github.com/orubus-dev/duck-ai-plugin/blob/83c5bc56a1f1d5934fdbca3d9590f77eaee07f93/duckai/src/main/java/com/orubus/duckai/VoiceEvents.kt). It handles partial transcripts, final output items and context formatting. The existing direct image request already uses the same tool and delegation flags. The networking library remains the audited local fork.

## Rebuild

Use a clean checkout of [orubus-dev/duck-ai-plugin](https://github.com/orubus-dev/duck-ai-plugin/tree/5c5b66ba6870f532d8e293335917b80b8dab2aad) at `5c5b66ba6870f532d8e293335917b80b8dab2aad`. With EXWA set to the app repository path and Android SDK and Gradle available, run these commands from the plugin checkout.

```sh
git apply "$EXWA/third_party/duck-ai/voice.patch"
cp "$EXWA/third_party/duck-ai/VoiceChat.kt" duckai/src/main/java/com/orubus/duckai/
gradle :duckai:assembleRelease :duckai:testReleaseUnitTest
cp duckai/build/outputs/aar/duckai-release.aar "$EXWA/app/libs/duckai-0.2.0-orubus.aar"
```

## Session format

The Android fork posts a JSON object containing the SDP offer to the session resource. The response is raw SDP. It uses only relay candidates and the account's existing provider session. Read Aloud uses the same live channel with local capture disabled. Callers can include up to six text exchanges from the current thread by choosing the switch before connecting. Read Aloud always excludes that context.

## Verification

The plugin tests cover the upstream library. ExWA adds relay parsing and transcript tests. Its isolated instrumentation supports `-e orubus voice` for audio negotiation with synthetic context and incoming energy, `-e orubus read` for the receive-only path, `-e orubus synthetic` for the complete provider check and `-e orubus studio` for unlinked UI checks. Live tests use provider quota. A silent test does not verify a real microphone or speaker.
