# JARVIS Android app integration

This is the imported Jetpack Compose app plus this repository's screen-capture,
accessibility and self-managed Telecom components.

## Build
Run in this directory: `./gradlew --no-daemon :app:assembleDebug`.
The APK is at `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions
builds and uploads it from the repository root workflow.

## Compatibility and permissions
- Minimum Android version: Android 10 (API 29).
- Native payload is limited to `arm64-v8a`.
- Screen capture requires Android MediaProjection consent.
- Screen control requires manually enabling the JARVIS accessibility service.
- Local calls use Android Telecom's self-managed account; carrier SIM calls are
  not intercepted or proxied. Keep the SIM as the normal outgoing account.

## Runtime boundaries
The native UI, settings, voice interaction, WhatsApp notification listener,
local RAG and device-control interfaces are packaged. Shell/coding operations
still require the JARVIS Termux runtime and bridge. Baileys WhatsApp connectivity
and external AI providers require configured runtimes/network access. No API
secrets are bundled.

A sub-20 MB process-memory target is not realistic for this feature set.
Measure idle and feature-active PSS separately on the tablet. ABI filtering
reduces packaged native payload, not runtime memory.
