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


## Persistent user data and in-app updates

JARVIS stores settings, memories and chat history in Android DataStore, and its Local RAG index/documents in app-private storage. Android's Auto Backup and device-transfer rules include user data such as DataStore settings/memories/chat history and the SQLite Local RAG database, while excluding encrypted provider secrets, Keystore-bound identity-graph ciphertext, and regenerable TTS/Mirage model caches. With Android backup enabled, eligible settings, memories, history and local app files can be restored after a reinstall or device migration; cloud backup/restore timing and availability are controlled by Android and the user's Google/device backup settings.

**For normal upgrades, do not uninstall JARVIS.** The app checks the stable `android-latest` GitHub release in the background after the first screen is shown. If a newer APK is available, it offers an Update action, downloads and verifies the APK package identity/version, then hands it to Android's package installer. Android requires the user to approve installation. Installing over the existing `com.jarvis` package with the same release signing key preserves the app's private databases, documents, settings, memories, chat history and downloaded model assets. JARVIS never silently replaces its own APK.

If Android asks for permission to install unknown apps, enable that permission for JARVIS in system settings and return to the app to retry. An uninstall still deletes local app data unless Android successfully restores an eligible backup; provider secrets are intentionally excluded and may need to be entered again.

## Low-power presence display

The HUD presence indicator is now a lightweight static Compose-drawn ring with state/audio-level feedback. It does not create an OpenGL surface, allocate particle buffers, or run a continuous graphics frame loop. This removes the old GPU dust-particle renderer from the visible HUD path and reduces idle rendering/battery work. Background OmniRoute health probes now run once per minute instead of every 10 seconds; explicit provider tests and settings changes still trigger immediate checks.

## First-run setup

1. Add a Groq API key in Engine settings.
2. Select and configure a TTS engine; download any optional ONNX voice pack.
3. Select Android Live STT or Whistle + Needle.
4. Enable WhatsApp auto-reply in Automate and pair a linked device. Review DM/group permissions and selected-group allowlist before enabling automatic sending.
5. Open Device Controls to enable JARVIS Accessibility and grant MediaProjection permission when screen sharing is needed.
6. Enable the JARVIS local call account and microphone permission for local JARVIS calls.

## Validation boundary

A successful GitHub Actions build proves that the APK compiles and packages. It does not prove that WhatsApp pairing, Android Telecom, microphone routing, accessibility gestures, or model inference work on a particular OEM device. Those require an on-device test. CI fails if either Mirage asset is missing or if the model checksum does not match.

## Native intelligence and background integrations

- **Gmail Digital Life checks:** connect Gmail first, then ask JARVIS to enable Gmail monitoring. WorkManager checks unread mail on a best-effort schedule with a 15-minute minimum interval. It is read-only, does not mark mail as read, and requires Android notifications to be enabled. Disable it by asking JARVIS to disable Gmail monitoring.
- **Tor research transport:** install and start Orbot (or another local Tor SOCKS proxy), then ask JARVIS to use Tor for web research. The default endpoint is `127.0.0.1:9050`. Only JARVIS web search and page fetch use this proxy; other app traffic is unchanged. Tor is off by default.
- **MCP:** ask JARVIS to register a remote MCP server using its public HTTPS endpoint, then list its tools. The Android client uses JSON Streamable-HTTP only; it does not launch stdio processes or shells. Local/private endpoints, redirects, nonstandard ports, and oversized responses are blocked. OAuth and SSE responses are not supported in this version.
- **Identity/context graph:** ask JARVIS to save context for an account you identify as your own. Account labels and context are stored locally with Android Keystore AES-GCM encryption; connector tokens are not copied into the graph. No account discovery or person lookup is performed.
- **Dynamic skills:** the workflow runner accepts bounded JSON steps for web search, Local RAG search, read-only social review, and device diagnostics. It does not execute Python, JavaScript, shell, arbitrary files, loops, or write actions.
- **Search cache:** public search result metadata is cached for six hours, up to 40 query entries.

The six-window workspace remains a desktop/web feature; Android uses its native HUD and floating assistant. Private-person phone-number and username OSINT is intentionally not provided. These integrations are native Android components and do not add a Termux dependency.


## OCRia Nano 1.5 in Local RAG

PDF and image ingestion uses the LiteParse WebAssembly runtime with OCRia-nano-1.5. It runs locally on the device CPU, preserves native PDF text where available, and adds OCR plus learned layout/table extraction for scanned pages. The app bundles the small LiteParse WASM runtime; OCRia model files are downloaded and checksum-verified on the first OCR import rather than inflating the APK with model weights. Parsing is serialized to one worker to limit peak memory. Existing native PDF text extraction remains the fallback when the OCR runtime cannot initialize.


## Dual-model local perception: OCRia Nano 1.5 + Cactus Mirage

The Android Local RAG importer runs OCRia Nano 1.5 for document text, tables and layout, then runs the already-bundled Cactus Mirage worker on images and up to eight rendered PDF pages. Mirage contributes scene descriptions, objects, visible text, relations and events to the same searchable document before the existing chunking, SQLite and BM25 stages. Both models run on-device, sequentially, and share one app-wide Mirage engine between the main HUD, global assistant and RAG; no second Mirage model copy or worker is created. The worker shuts down after two minutes without an analysis request and starts again on demand, releasing its resident model memory while idle.

Live screen capture and perception run OCRia Nano 1.5 and that same Mirage worker sequentially through `ScreenFrameBus` and `NativeScreenPerceptionEngine`: OCRia contributes text/layout while Mirage contributes scene/object/relation evidence. Accessibility remains the source of actionable element indexes; neither model's detections are treated as click coordinates. Raw screen frames remain local and ephemeral. The shared Mirage worker is automatically stopped after two minutes idle to reclaim RAM.
