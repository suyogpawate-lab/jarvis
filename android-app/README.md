# JARVIS Android app

This is the standalone Android project under `android-app/`. It targets Android 10+ and currently builds an ARM64 debug APK through `.github/workflows/android-app.yml`.

## Included in the Android build

- Native Compose HUD, settings, automation, memory, and chat-history UI.
- Groq API client with encrypted key storage and key rotation.
- OmniRoute API client. OmniRoute itself is a separate service; set its reachable LAN/HTTPS base URL in Engine settings.
- Android Live STT, Groq Whisper fallback, and bundled offline Whistle + Needle STT.
- TTS engine selection and persistent speed/pitch controls.
- Android MediaProjection screen capture and an AccessibilityService control channel on loopback.
- Mirage screen analysis using the local Cactus Mirage model. CI builds the ARM64 worker from the included C++ source and the checksum-pinned official Cactus 4.0.0 Android static runtime, then downloads the pinned 21.6 MB Mirage model and verifies its SHA-256 before packaging. The worker and model are extracted to app-private storage and run locally; captured frames are not sent to a remote vision API.
- Embedded Node.js Mobile runtime and private Baileys linked-device bridge. Node is installed by the CI workflow; the Baileys production dependency tree and bridge script are packaged as a private runtime asset.
- Local Android Telecom call-provider UI and an in-app speech → transcription → AI → TTS loop. This is a separate JARVIS call account; it does not intercept carrier SIM calls.

## Build

The CI workflow installs JDK 21, Node 24.20, Android SDK platform/build tools, NDK 26.3, and CMake 3.22.1. It fetches a checksum-pinned Node.js Mobile arm64 runtime; builds Mirage's worker against the pinned Cactus Android ARM64 static library; downloads and SHA-256 verifies the pinned Mirage model; installs WhatsApp production dependencies; creates `whatsapp-runtime.zip`; builds `:app:assembleDebug`; and uploads `JARVIS-Android-debug`.

## First-run setup

1. Add a Groq API key in Engine settings.
2. Select and configure a TTS engine; download any optional ONNX voice pack.
3. Select Android Live STT or Whistle + Needle.
4. Enable WhatsApp auto-reply in Automate and pair a linked device. Review DM/group permissions and selected-group allowlist before enabling automatic sending.
5. Open Device Controls to enable JARVIS Accessibility and grant MediaProjection permission when screen sharing is needed.
6. Enable the JARVIS local call account and microphone permission for local JARVIS calls.

## Validation boundary

A successful GitHub Actions build proves that the APK compiles and packages. It does not prove that WhatsApp pairing, Android Telecom, microphone routing, accessibility gestures, or model inference work on a particular OEM device. Those require an on-device test. CI fails if either Mirage asset is missing or if the model checksum does not match.
