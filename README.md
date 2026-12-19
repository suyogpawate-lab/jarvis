# JARVIS

A personal assistant built for Android and Termux. JARVIS combines natural-language conversation, phone and shell actions, persistent memory, web search, optional voice input/output, Gmail and WhatsApp integrations, background jobs, scheduled actions, and a local document knowledge hub.

> **Important:** JARVIS can run commands on your phone and access personal data through permissions you grant it. Multi-step tasks run ordinary actions without an extra task-level approval; destructive data-loss actions still pause for confirmation. The shell command guard remains a separate safety layer, not a sandbox.

## Install

## Standalone Android APK

[**⬇ Download JARVIS for Android (ARM64)**](https://github.com/suyogpawate-lab/jarvis/releases/download/android-latest/JARVIS.apk)

Latest standalone Android APK (v1.8). One-click direct download; requires Android 10 or newer on an ARM64 device. The Android package ID is `com.jarvis`, preserving the established JARVIS app identity. The Engine tab now loads the complete supported Edge, Piper, Kitten Pico, Kokoro English, and Phonon 31M voice catalogues; only the selected Piper/Phonon voice and selected Kokoro checkpoint are downloaded, while bundled Kitten/Kokoro archive formats are read for the selected voice. This build includes the on-device OpenWakeWord **Hey Jarvis** detector, background TTS warm-up, Android-configured system TTS, call-specific use of the configured JARVIS TTS provider, local Phonon 31M, and downloadable English voice catalogues for the supported Piper, KittenTTS Pico, Phonon and Kokoro models. The voice patch shortens Piper sentence gaps and trims long VITS silence tails, initializes Android TTS through the platform-selected default engine, and labels Phonon as a local ARM64 engine with explicit provider/fallback diagnostics.

Discussion now follows the Termux `core/discussion.py` and `routing/model_registry.py` design: the topic is classified into simple, creative or complex, each roster participant is sent to its own configured OmniRoute model ID, Groq participants remain where the registry specifies them, and final synthesis uses `auto/best-reasoning`. Screen perception combines local OCRia Nano 1.5 text/layout extraction and Cactus Mirage scene/object understanding with a fresh, redacted Android Accessibility hierarchy. Both models process the live frame locally and sequentially; raw pixels are never sent to the reasoning provider. Screen control uses validated accessibility targets, a single-action planner and a post-action snapshot check. To use it, open JARVIS Device Controls, enable J.A.R.V.I.S. in Android Accessibility settings for control, and start live cast for visual perception. The **Check screen services** action reports whether a fresh frame stream and the Accessibility permission are active. Raw screen frames remain on-device; the reasoning model receives text-only visual descriptions and redacted hierarchy data.

Local RAG document ingestion now uses LiteParse with OCRia-nano-1.5 for scanned PDFs and images. The parser runs locally through WebAssembly on the device CPU, preserves searchable PDF text, and adds multilingual OCR plus layout/table-aware Markdown extraction. The compact WASM runtime is packaged in the APK; the verified OCRia model files are downloaded on first OCR use rather than inflating every APK install by roughly 55 MB. Parsing is limited to one worker to control peak memory. Termux Knowledge Hub uses the same LiteParse/OCRia pipeline through a resident Node.js WASM worker, with its existing Tesseract and native PDF extraction retained as fallbacks. The Termux installer provisions the WASM runtime; the multilingual OCRia model bundle is fetched and checksum-verified only when OCR is first needed. Termux RAG also runs the existing persistent local Cactus Mirage worker alongside OCRia: OCRia supplies document text/layout, while Mirage adds scene, object, visible-text, relation and event descriptions for imported images and (when Poppler is installed) up to eight rendered PDF pages. The combined output enters the existing SQLite FTS5/BM25 pipeline. Both analyses are local and sequential; Mirage failure never blocks OCRia/Tesseract extraction.

The Android presence display uses a lightweight static Compose-drawn status ring instead of the former OpenGL dust-particle renderer, removing the continuous graphics loop from the HUD. Background OmniRoute health probes run once per minute rather than every 10 seconds. A single app-wide Mirage worker is shared by screen perception and both RAG entry points, then shut down after two idle minutes to reclaim model RAM. The app checks the stable GitHub APK release at startup and offers an in-place update through Android's package installer; installing over the existing package preserves app-private data. Android Auto Backup/device-transfer covers eligible user data such as settings, memories, chat history and the Local RAG database when backup is enabled. Encrypted provider secrets, Keystore-bound identity data and regenerable TTS/Mirage model caches are excluded. ONNX speech inference is capped at two CPU threads. The v1.8 release asset is rebuilt by GitHub Actions after Android unit tests and APK validation. The Phonon ARM64 worker is bundled; its model and selected voice download on demand. The Android System TTS provider follows the voice selected in Android Settings, and JARVIS calls use the configured JARVIS TTS provider. The Android source tree is intentionally not kept on `main`. The original Termux JARVIS project and its installation instructions remain below.

**11 December 2026 integration fixes:** separated the Termux Phonon service and Android owner-call bridge from the Sherpa TTS port; removed Piper's excessive terminal-period tail; exposed Local and Custom AI provider choices; fixed the embedded Baileys pairing-token startup race; made Android system TTS wait for actual utterance completion while preserving Android's selected engine/voice; normalized JARVIS pronunciation; and added a deduplicated owner-call tool for tasks blocked on an owner decision; the Android speech-sanitizer compile issue found in CI has also been corrected. Complex reasoning and multi-agent discussions continue to route through OmniRoute, with Groq handling native tool execution.


Use **Termux on Android**. Install [Termux](https://f-droid.org/packages/com.termux/) and the [Termux:API Android app](https://f-droid.org/packages/com.termux.api/) from F-Droid. The installer also installs the Termux-side `termux-api` package.

```bash
pkg update
pkg install -y git
git clone https://github.com/suyogpawate-lab/jarvis.git
cd ~/jarvis
bash install.sh
```

Installer options:

```bash
bash install.sh                 # core install and guided setup
bash install.sh --skip-setup    # install dependencies without launching guided setup
bash install.sh --skip-osint    # skip optional OSINT tool clones/dependencies
bash install.sh --with-voice    # install OpenWakeWord dependencies + Needle/Whistle STT
bash install.sh --with-phonon   # build ptts and download Phonon q8 model + voice embeddings
bash install.sh --with-kitten   # install lightweight KittenTTS Pico ONNX runtime
bash install.sh --help          # show installer options
```

The optional voice setup downloads the Android ARM64 Needle runner and Whistle speech model, and installs OpenWakeWord dependencies. Python audio dependencies may still fail on Android if compatible wheels are unavailable. Core JARVIS does not require optional voice packages.

### KittenTTS Pico (bundled local voice backend)

KittenTTS is integrated into the JARVIS repository; it no longer depends on a separate `~/KittenTTS` checkout or an external worker file. Install its lightweight ONNX path with:

```bash
bash scripts/install_kitten_tts.sh
# or include it in the main Termux installer:
bash install.sh --with-kitten
jarvis-setup voice
```

The installer pins KittenML 0.9.7 without its heavyweight PyTorch stack, uses Termux's ONNX Runtime package, and installs the lightweight phonemization dependencies. Its Pico English frontend has a safe unknown-token path and falls back to eSpeak NG when the optional Misaki/PyTorch frontend is unavailable; this Termux configuration does not require spaCy or NLTK. The worker imports the installed KittenML package, rejects imports from a sibling `~/KittenTTS` checkout, and keeps all JARVIS-owned code, logs and generated audio under `~/jarvis`. The Pico model weights are downloaded from Hugging Face on the first worker start and cached locally; they are not committed to Git. The worker stays resident, preloads the model once, and exposes only a loopback socket to JARVIS. Model files are cached under `cache/huggingface/` and generated audio under `cache/kitten_tts/`, both inside the JARVIS checkout by default. Set `JARVIS_KITTEN_OFFLINE=1` after the model has been cached to disable network access for model loading. The selected voice is configured through `jarvis-setup voice` or `JARVIS_KITTEN_VOICE`.

This backend is optional because its Python frontend dependencies and model download are separate from the core JARVIS install. It uses the compact Pico ONNX model rather than KittenTTS's much larger PyTorch model family.

## Local AI and provider switching

Switch the primary chat model at any time with:

```bash
jarvis-setup ai
```

JARVIS supports Groq (default, full tool calling), a local OpenAI-compatible endpoint
(such as Ollama), or a custom OpenAI-compatible API. Local and custom endpoints are
chat-only by default; actions are routed through Groq unless tool calling is explicitly
enabled for a model that has been verified to support it. The LFM2.5 350M preset is
intended for lightweight conversation, not reliable tool execution.

For the Ollama LFM2.5 350M preset, see [docs/local-ai.md](docs/local-ai.md) and
`Modelfile.lfm2.5-350m`. JARVIS packs relevant persistent memory, recent turns, and
the current request into a bounded context for small local models. This helps context
continuity but cannot remove the reasoning limitations of a 350M-parameter model.
Provider changes apply after restarting JARVIS.

## First-time setup and configuration

The installer places `jarvis-setup` in Termux's command path, so it works from any directory. Run the guided setup with:

Run the guided setup from the project directory:

```bash
jarvis-setup
```

You can also configure one part at a time or inspect configuration status:

```bash
jarvis-setup keys
jarvis-setup gmail
jarvis-setup whatsapp
jarvis-setup contacts
jarvis-setup --status
```

| Setup section | What to configure |
|---|---|
| `keys` | Groq and OmniRoute provider settings. Optional search/lookup keys include Brave, Bing and Veriphone. |
| `coding` | Select Claude Code, Codex, Cline, Freebuff, or any custom coding CLI and its workspace. |
| `gmail` | Gmail account(s) and a Google [App Password](https://myaccount.google.com/apppasswords), not your normal account password. Enable 2-Step Verification and ensure IMAP access is available. |
| `whatsapp` | Link WhatsApp with a pairing code or QR code. Pairing code is convenient when WhatsApp is on the same phone. |
| `contacts` | Optionally sync Android contacts and maintain a priority-people list. Android may ask for permission. |
| `voice` | Select Edge TTS, Piper, Phonon, Kokoro, or KittenTTS Pico (30 voices across 8 languages). Piper provides one multilingual voice manager with official and optional community voices. You can change this later with `jarvis-setup voice` or `./voice-config`. |

Press Enter to keep existing values or skip optional questions. Completed sections are saved as you go.

Secrets and personal state belong in local, git-ignored files such as `.env`, `contacts.json`, `priority_contacts.txt` and `whatsapp/auth/`. Never commit these files or paste API keys into public issues. See [`.env.example`](.env.example) for supported environment variables.

## Start and exit JARVIS

From `~/jarvis`, start the main terminal interface:

```bash
jarvis
```

Or start the simpler command-line interface:

```bash
jarvis-cli
```

Type a request and press **Enter**. The UI shows JARVIS's standby, listening, thinking, speaking and alert states. The plain CLI prints responses and accepts typed or available voice input. Type `exit` or `quit` to leave the CLI; in the UI, use `/q`, `/quit`, `/exit` or **Ctrl-C**.

### Terminal UI keyboard controls

- **Left / Right:** move the cursor; **Ctrl/Alt + Left/Right:** move by word.
- **Home / End** or **Ctrl-A / Ctrl-E:** move to the start/end of the input.
- **Up / Down** or **Ctrl-P / Ctrl-N:** browse previous prompts when not scrolling a long response.
- **Ctrl-Up / Ctrl-Down** or **Page Up / Page Down:** scroll a long response.
- **Backspace / Delete:** edit text; **Ctrl-U:** clear the input line; **Ctrl-W:** delete the previous word.
- The UI has visual-only state previews: `/listening`, `/thinking`, `/speaking`, `/alert`, `/standby`.

## What to ask JARVIS to do

Most tasks are requested in ordinary language. These are examples of supported routes and useful starting prompts; exact results depend on Android permissions, installed apps, configured accounts, network access and running services.

### Phone and system control

Try prompts such as:

```text
open WhatsApp
open Wi-Fi settings
show battery status
show RAM and storage
list installed apps
list running processes
check if whatsapp_daemon.sh is running
```

JARVIS can perform local Android actions, inspect system resources, launch supported apps/settings, inspect processes and run shell commands. App aliases are defined in the code, so an app that is not recognized may need a package-name alias. Phone-control capabilities depend on Termux:API and Android permissions.

### Web search and deeper research

```text
search the web for Android 10 Termux limitations
deep search how Whisper.cpp works on Android pages 10 depth 3
```

A normal web search gathers a small set of results and asks the fast agent to summarize the evidence. `deep search` invokes the deeper research/crawling route. Search providers and results depend on network availability and the configured providers/keys.

### WhatsApp messages and phone calls

Examples:

```text
Ask Rahul on WhatsApp if he can send me the physics notes.
Tell Mom on WhatsApp that I'll be home late.
wa send Rahul "I'll call you later"
call Rahul
```

JARVIS can resolve names from Android contacts and send messages through the linked WhatsApp bridge. Unquoted natural-language requests may have a message drafted; when you need the **exact wording**, put it in quotes as in the `wa send` example. Direct messages and group messages have different flows: **group messages require explicit confirmation** before sending. A `call <contact name>` request uses the Termux phone-call integration; verify the resolved contact before proceeding.

#### Conservative WhatsApp auto-replies

The optional direct-message auto-reply worker runs in the background and uses recent chat history, Groq tool calls, Knowledge Hub search, and filename-only search in approved shared media folders. It sends grounded replies automatically. If a request only lacks a detail, it asks the contact a concise clarification rather than interrupting the owner. Only genuine owner-only decisions and security/privacy incidents create a local review; JARVIS does not send a generic "I'll check with the owner" acknowledgement.

```text
wa-reply <review-id> 1
wa-reply <review-id> 2
wa-reply <review-id> skip
```

Owner reviews are local-only and are reserved for security/privacy decisions or genuine personal commitments. `skip` sends nothing. Messages that need no response are silently skipped. Auto-replies are direct-message only; group messages are not auto-replied to. Automatic file/media sending is restricted to phone numbers listed in `JARVIS_WA_FILE_CONTACTS` (comma-separated numbers including country code). Device lookup searches only Pictures, DCIM, Downloads, Documents, Movies, Music, and the standard WhatsApp Media folder under shared storage; optional additional directories can be configured in `JARVIS_WA_MEDIA_DIRS` (paths separated by the platform path separator). It does not read WhatsApp's private database or Android app-private storage. Filename search is limited to common image/video/audio/document types, files up to 25 MB, and paths inside those approved folders. Executables, archives, credential-like names, and files reported as malicious are not automatically sent. Termux must have shared-storage permission for these folders to be visible. Set `JARVIS_WA_AUTOREPLY=0` to disable the worker.

To link or relink WhatsApp, use `jarvis-setup whatsapp`. Start the bridge separately if it is not already running:

```bash
wa
# or:
bash whatsapp_daemon.sh
```

The main JARVIS runtime also attempts to start the bridge when needed. Do not run multiple copies unnecessarily.

### Unified digital context

JARVIS is designed around one local intelligence and memory layer rather than unrelated platform-specific bots. The WhatsApp worker can combine its conversation history with relevant durable JARVIS memory, and stores a local, service-scoped conversation index in `data/unified_context.db`. Private conversation threads remain partitioned: a WhatsApp group transcript is not automatically mixed with another person's private chat. Cross-service identity matching and full autonomous Instagram/other-platform conversation management are not yet implemented; each platform remains limited by its available API, account type, and granted permissions.

### Social accounts and feed review

JARVIS includes optional social integrations for GitHub, Reddit, YouTube, Instagram, Facebook Pages, and LinkedIn. Ask naturally, for example:

```text
Which social accounts are connected?
Catch me up on the best posts about robotics and physics.
Review my YouTube subscriptions and Reddit feed, but keep it to 10 items.
Star the suyogpawate-lab/jarvis repository on GitHub.
```

The feed reviewer creates a finite digest, deduplicates items, ranks them against a topic, filters Reddit mature posts, and preserves source links. It does not automatically like, vote, comment, follow, repost, or publish. Explicitly requested actions are supported only where the platform API and granted scopes permit them.

Configure tokens in the private `.env` file; see [social/README.md](social/README.md) for variables, supported actions, and setup limitations. This initial release reads pre-authorized tokens; it does not yet include an in-app OAuth login/refresh wizard. A configured token is not proof of valid permissions.

#### Native app connections

The new native connectors use official provider APIs, OAuth authorization, local token storage, signed webhooks, and background workers. No paid integration broker or hosted Composio session is required. Each connector is implemented and maintained inside JARVIS. Provider permissions still apply: an API cannot expose actions or private data that the provider does not grant to the account. These integrations are **background-only**: they do not tap, scroll, read screens, launch foreground app workflows, or use Accessibility/UI automation as a fallback. If a provider does not expose a capability through an API or webhook, JARVIS reports it as unavailable rather than simulating a human through the app UI. The existing Baileys-based WhatsApp Web bridge is a separate legacy integration and is not the official WhatsApp Cloud API.

The native connector foundation includes:
- `integrations/oauth.py`: OAuth 2.0 Authorization Code + PKCE, one-time state validation, refresh-token support, and restrictive local token-file permissions.
- `integrations/__main__.py`: local loopback OAuth callback and account-management CLI.
- `integrations/providers.py` and `integrations/connectors.py`: host-pinned API clients and bounded Gmail, GitHub, Reddit, YouTube, Meta Pages, and LinkedIn profile operations.
- `integrations/tools.py`: read-only provider tools registered in the Groq tool loop when extensions are enabled.
- `integrations/webhooks.py` and `integrations/webhook_server.py`: HMAC signature/replay verification and loopback GitHub/Meta webhook receiver routes.
- `integrations/background.py`: durable SQLite queue with retry/backoff and persisted status.
- `integrations/worker.py`: detached periodic read-only sync for connected providers into the local service-partitioned context store; controlled by JARVIS_NATIVE_INTEGRATIONS_WORKER and JARVIS_INTEGRATION_SYNC_INTERVAL.

Configure provider developer-app credentials in the private `.env`, register the callback URI `http://127.0.0.1:8767/callback` with the provider, then run `python -m integrations list` and `python -m integrations connect github` (replace `github` with `google`, `reddit`, `youtube`, `meta`, or `linkedin`). Use `python -m integrations refresh PROVIDER` and `python -m integrations disconnect PROVIDER` for token maintenance. Google and YouTube require separate OAuth app configuration in this initial registry. Some providers require app review, special account types, or permission approval; the default scopes are deliberately conservative.

This is not a universal full-access integration. The webhook receiver binds to loopback port 8768 and supports signed GitHub/Meta events plus Meta's verification challenge. Remote provider callbacks require a trusted HTTPS reverse proxy/tunnel, provider-side webhook configuration, and secrets in the private .env; it does not create public ingress or register subscriptions automatically. The detached worker performs periodic read-only sync for connected providers, but it is not an Android system service and Android may stop it under battery/lifecycle constraints; check data/native_integrations_worker.log and the PID file when troubleshooting. The OAuth token file is permission-restricted, not encrypted with Android Keystore. Unsupported API capabilities remain unavailable rather than using screen interaction.


## Gmail

After configuring Gmail with `jarvis-setup gmail`, ask JARVIS in natural language to search or summarize recent email, find messages, or send an email. Gmail uses IMAP/SMTP and a Google App Password. If several accounts are configured, setup can select a default account. Email access will not work until valid credentials and network connectivity are available.

### Coding / programming backend

JARVIS has a separate, configurable coding-agent backend for repository work. It does not replace Groq for normal conversation or OmniRoute for JARVIS's existing reasoning/planning paths. The default preset is Claude Code; Codex CLI is also built in. Cline, Freebuff, and other local coding agents can be connected with a custom command template.

Configure it interactively:

```bash
jarvis-setup coding
```

After configuration, use ordinary language. For example, ask JARVIS to “inspect this repository, fix the failing parser tests, and run the test suite.” Requests to build, modify, debug, test, or otherwise work on software are automatically routed to the selected coding CLI. Conceptual questions such as “What is a Python generator?” remain with the conversational assistant. Other JARVIS tasks continue through their existing routes.

Configuration is stored in the private, git-ignored `.env` file:

| Variable | Purpose |
|---|---|
| `JARVIS_CODING_BACKEND` | `claude-code`, `codex`, `cline`, `freebuff`, or `custom` |
| `JARVIS_CODING_COMMAND` | CLI command template; must contain `{prompt}`; may contain `{workspace}` |
| `JARVIS_CODING_WORKSPACE` | Project directory the coding agent operates in |
| `JARVIS_CODING_TIMEOUT` | Maximum run time in seconds (30–7200) |

Examples: Claude Code uses `claude -p {prompt}`; Codex uses `codex exec {prompt}`. For Cline, Freebuff, or another tool, enter the command syntax supported by the installed CLI version. Authentication and provider routing remain managed by that CLI, so an existing Claude Code → OmniRoute setup can continue to work without coupling JARVIS to OmniRoute.

The adapter invokes an argument vector without a shell, runs in the configured workspace, stores process output in temporary files to avoid unbounded RAM use, and enforces a timeout. It does not install coding agents or configure their credentials. Keep API keys out of command templates; use the CLI's normal authentication or environment configuration. A coding agent can modify files and run commands with the permissions of its own process; use a dedicated workspace and review changes. Its own approval/sandbox settings remain in force.

### Memory and multi-agent discussion

JARVIS has persistent personal/project memory and can use relevant stored context in later responses. Useful explicit commands:

```text
/remember I prefer concise technical explanations
/project JARVIS is installed in ~/jarvis on Termux
/memory
/memory personal
/memory project
/discuss Termux-compatible offline speech recognition
/discuss5m compare local STT options for Android
```

`/remember` saves personal memory; `/project` saves project memory. `/memory` displays memory, with optional `personal` or `project` filters. `/discuss` starts a multi-agent discussion; a duration suffix such as `/discuss5m` requests a five-minute discussion (duration is capped at one hour).

### Shell commands and background jobs

Explicit dispatcher commands include:

```text
/doctor
/health
/agent help
/agent history
/agent do <goal>
/agent plan <goal>
/agent run <task-id>
/agent status <task-id>
/agent list
/agent approve|deny|cancel <task-id>
/task plan <step 1> || <step 2> [|| ...]
/task run <task-id>
/task status <task-id>
/task list
/task approve <task-id>
/task deny <task-id>
/task cancel <task-id>
/skill help
/skill list
/skill suggest
/skill save <completed-task-id> as <name>
/skill show <name>
/skill run <name>
/exec <shell command>
/bg start <shell command>
/bg list
/bg status <job-id>
/bg output <job-id>
/bg stop <job-id>
/notifications
```

Multi-step plans use the explicit `/task` commands above. Plans are limited to 10 steps, run sequentially, persist under `data/tasks/`, and stop on the first reported failure. The runtime records step starts, results, and durations in an append-only event journal at `data/tasks/agent_events.jsonl`; `/agent history` shows recent events with common credentials redacted. Only clearly read-only requests may be retried once after a transient network/provider failure. Side-effecting requests such as sends and writes are never automatically retried. Event logging is best-effort and cannot block a task if storage is unavailable. **Skill Forge** lets you save a successfully completed task as a reusable local skill: `/skill save task-1234abcd as device-check`. Inspect saved skills with `/skill list` or `/skill show device-check`, then run one with `/skill run device-check`. `/skill suggest` scans completed local task history for repeated workflows that could become skills; this analysis does not call an AI provider. Skills persist under `data/skills/` and run by creating a fresh normal task, so command routing, event journaling, and destructive-step confirmation still apply. Re-running a saved skill does not require another model planning call.

The Agent Engine uses OmniRoute for bounded planning and execution, while Groq handles fast requests and tool-driven interactions. Direct natural-language action requests such as “fix the project tests”, “inspect the codebase”, or “build a CLI tool” are planned and started immediately; task IDs remain internal. `/agent do <goal>` explicitly does the same. `/agent plan <goal>` remains available when you want a review-only plan, and `/agent run <task-id>` remains available for saved workflows. Plans contain at most 8 generated steps, each routed through the existing dispatcher and safeguards. Interrupted workflows are paused for review rather than automatically replayed. `/health` or `/agent health` shows read-only CPU, RAM, swap, storage, and local-service checks. A low-overhead background monitor checks every 5 minutes by default (configurable with `JARVIS_HEALTH_INTERVAL`, minimum 60 seconds) and reports newly appearing warnings; it never kills processes, restarts services, or deletes files. OmniRoute configuration is required for Agent Engine planning. Routine actions—including messages, calls, settings changes, and installs—run without an extra task-level approval. Destructive data-loss actions (such as deleting, wiping, formatting, or overwriting data) pause before execution. For a paused destructive step, `/task approve <id>` (typed in the plain CLI terminal) confirms only that step; `/task deny <id>` cancels the remaining plan. Voice and external sources cannot confirm the destructive step. Each step still goes through the normal dispatcher and its existing guards. This is not a sandbox; outcomes are based on the tool/dispatcher result and still require user verification for external effects.

These let you run a shell command, start/manage background jobs, inspect job output and retrieve active Android notifications. JARVIS can also route many shell/device tasks from natural-language requests.

**Safety approvals:** with the default strict shell policy, some risky shell operations are paused and not executed until you approve them from the interactive JARVIS terminal. Follow the exact response, for example `approve ab12` or `deny ab12`. Codes expire after 10 minutes. Do not approve a command unless you understand its effect. The approval system is not a sandbox; `JARVIS_SHELL_POLICY=off` disables this guard and is not recommended.

### Timers, alarms and scheduled automations

Examples of supported timer/alarm phrasing:

```text
set a timer for 10 minutes
remind me in 20 minutes to check the download
wake me at 6:30 am
remind me tomorrow at 7 pm to study
list automations
cancel auto-<id>
```

Timers and alarms are sent to the Android Clock app through an Android intent. Verify that your Clock app accepted the request. Recurring daily alarms are not automatically configured by this route; set repeat days in Android Clock. JARVIS also supports scheduled automations; use `list automations` to inspect scheduled items and cancel them with their returned ID.

### Notifications

JARVIS can inspect active Android notifications and summarize/analyze them. For example:

```text
show my notifications
summarize my notifications
```

Grant notification access/permissions when Android requests them. Notification availability and content are controlled by Android and the source apps.

### Event-driven autonomy and overnight planning

The autonomy supervisor records metadata-only events from health warnings, newly observed Android notifications, incoming WhatsApp direct messages, and scheduled jobs. Notification titles/bodies and WhatsApp message text are **not** copied into autonomy state or treated as instructions. The existing WhatsApp worker remains the sole DM reply worker; this integration does not create a second sender or change its existing reply policy.

Unattended autonomy is restricted to exact, fixed read-only operation IDs. It can record that an event was observed, collect a health snapshot, or inspect the foreground Android activity. It cannot execute arbitrary shell text, send messages, share files, change settings, or perform destructive Android actions. Android back/home/recents/notification-shade navigation is available only through a local CLI request followed by explicit mission approval; arbitrary taps and text entry are not exposed to autonomy.

Daily overnight planning is enabled by default; set `JARVIS_OVERNIGHT_PLANNING=0` to disable it. It runs at 03:00 device-local time by default (configure with `JARVIS_OVERNIGHT_HOUR` and `JARVIS_OVERNIGHT_MINUTE`), uses aggregate autonomy counters only for up to three review suggestions, and never executes those suggestions. Optional deep research is limited to up to three owner-configured topics in `JARVIS_OVERNIGHT_RESEARCH_TOPICS` (comma-separated in `.env`); each topic uses the existing bounded DeepSearch crawler with at most five initial results and its mobile resource/time limits. Research summaries and suggestions are saved in `data/autonomy/overnight_plan.json` with private file permissions. No research topic is inferred from notifications or WhatsApp content. View the latest result with `/autonomy plan`. Local Android navigation requests use `/autonomy android back|home|recents|notifications`; inspect the mission in `/autonomy status` and approve its ID locally. `/autonomy android snapshot` requests a read-only accessibility snapshot. A device that is asleep or has killed Termux may miss the scheduled run; this is not an Android alarm or guaranteed always-on service.

## Optional voice input and speech output

The core installer does not force-install all voice dependencies. To attempt the optional voice setup:

```bash
bash install.sh --with-voice
```

This installs OpenWakeWord dependencies and downloads the ARM64 Needle runner and `whistle.cact` model; it no longer builds Whisper.cpp or downloads the Whisper tiny model. Python audio dependencies may still be incompatible with some Android/Termux environments. Grant microphone permission and confirm that the microphone backend works. JARVIS may disable voice input when its listener or model is unavailable. Speech output uses the configured TTS path and may require network access depending on the provider.



### Speech output providers and low-latency chunking

JARVIS keeps Edge TTS as the default and supports local Piper, Phonon, Kokoro and KittenTTS. Choose during setup or change later:

```bash
./voice-config
jarvis-setup voice
```

Choose **Edge** for the network-based en-GB-RyanNeural voice. **Piper** is the unified local multilingual voice manager: it searches the full official Piper catalogue, downloads only the selected ONNX model and matching JSON config, and can optionally import a community voice from its model/config HTTPS URLs. Official entries include language, region, quality, speaker count and the model card; review each model's license before using it. To install additional voices or switch between installed voices, rerun `jarvis-setup voice`. **Phonon** uses Gradium's local Rust `ptts 0.9` runtime. Choose Phonon 4.5M (11.5 MB q8, nine built-in voices), Phonon 6.8M (14.6 MB q8, the custom JARVIS safetensors voice is the default when present, plus the full official English voice catalogue), or retain the legacy 31M checkpoint. The 4.5M model is the smallest option for constrained devices; both compact models speak English at 24 kHz. **Kokoro-82M** loads the model pack matching the selected one of 157 stock voices and preloads a matching LPC-whisper style. Normal-size replies are sent as one utterance: one phonemizer pass and one ONNX inference, with a context-limit split only when the 510-token window is exceeded. An optional `kokoro-v1.0.int8.onnx` / `kokoro-v1.1-zh.int8.onnx` placed in `models/kokoro82m/` is preferred over FP16; XNNPACK is attempted for INT8, with CPU fallback. No INT8 model is bundled or fabricated. Voice setup pre-renders ten wake-word greetings plus a final idle-timeout sign-off with the selected speech provider and voice. After 20 seconds of inactivity, JARVIS plays the sign-off once at 22% playback volume and immediately exits continuous-conversation mode; there is no second listening window. The quiet playback mode works with every selected TTS provider while retaining its voice. It is a low-volume whisper-style effect, not a separately trained breathy-whisper model.

Install Phonon explicitly (the model download and Rust compilation are optional and are not forced on core-only installs):

```bash
bash install.sh --with-phonon
jarvis-setup voice
```

The installer reuses an existing Phonon 0.9 `ptts` binary, installing it only when missing or outdated, then builds the persistent Rust worker. It does not pre-download both checkpoints; `jarvis-setup voice` downloads or imports only the model you select under `~/models/`. The supplied `models.zip` can be imported for the selected model with `python scripts/prepare_phonon_assets.py --model 6.8m --archive /path/to/models.zip` (or `--model 4.5m`); the 6.8M archive also contains the optional `jarvis` voice embedding. Without the archive, the installer downloads the official Hugging Face files (these gated model repositories require accepting their terms and may require `HF_TOKEN`). Choose the model and voice in `jarvis-setup voice`, or set `JARVIS_PHONON_MODEL` and `JARVIS_PHONON_VOICE` in `.env`. The 4.5M model has nine built-in voices: Tilly, Reuben, Sterling, Russell, Toby, Harper, Marlowe, Brooklyn and Freya. The 6.8M model imports every supplied custom voice embedding from the archive. When `voices/jarvis.safetensors` is present, JARVIS selects it by default. The voice selector also displays the complete official Phonon catalogue; it downloads only the selected catalogue voice, and the model's language compatibility still applies (choose English voices for 6.8M). The original 31M model remains supported for existing installations. The compact model weights and voice assets are CC BY-NC 4.0 (non-commercial use only); the Phonon runtime is separately licensed MIT OR Apache-2.0. Once installed, synthesis works offline.

All JARVIS-owned Piper assets and generated audio remain in repository-local directories such as `lib/piper/`, `models/piper/`, and `cache/piper/`. Existing Piper asset migration copies rather than moves source files and does not replace Termux shared ONNX Runtime libraries. Sherpa model downloads and Python dependencies are installed only if you choose the Sherpa voice, rather than being downloaded during every core installation. Do not commit model files or private runtime libraries.

Long answers are processed at sentence boundaries, preserving commas and phrase prosody. Local Piper and Phonon synthesize the next sentence while the current sentence plays. A new response interrupts playback and discards queued chunks. The provider and voice preferences are stored in the git-ignored `.env` file.

The acoustic wake phrase is **“Hey Jarvis”**. After the first recognized command, voice input enters continuous-conversation mode: follow-up speech is captured without another wake phrase, and JARVIS plays one pre-rendered quiet sign-off after 20 seconds of inactivity, then immediately returns to wake-word standby. Say **“Goodbye Jarvis”** to end the conversation immediately. Configure the idle window with `JARVIS_CONVERSATION_TIMEOUT` (seconds; minimum 5). JARVIS's own TTS playback keeps the conversation active and is muted from input capture. The detector consumes 16 kHz mono signed 16-bit PCM frames; Whistle transcribes each utterance after a pause. Run these checks from `~/jarvis`:

```bash
python scripts/test_voice.py imports
python scripts/test_voice.py files
python scripts/test_voice.py mic
python scripts/test_voice.py stt
python scripts/test_voice.py wakeword
```

`wakeword` tests the real acoustic model against the live microphone for up to 15 seconds; say “Hey Jarvis” when prompted. In `jarvis.py`, recognized commands enter the CLI input queue. In `jarvis_ui.py`, the UI polls that same queue and sends recognized commands through its normal response pipeline. Look for `[VOICE] Microphone stream active` in `data/ui.log` when using the UI, then `[VOICE] Wake phrase detected` and `[VOICE] Recognized command` during a successful end-to-end test.

## Local Knowledge Hub (RAG/document library)

Start the local document web interface:

```bash
rag
# or:
nohup python knowledge_hub/app.py > /dev/null 2>&1 &
```

Open [http://127.0.0.1:8766](http://127.0.0.1:8766) on the same Android device. The upload form accepts an optional display filename; the original file extension is preserved, and re-uploading identical content updates its display name. Text-search indexing is available for `.txt`, `.pdf`, and `.docx`; common images are retained and OCR is attempted through Tesseract if available. Other retained assets include GIFs, common image/video/audio formats, archives (ZIP/TAR/GZ/7Z/RAR), structured/text files (CSV/JSON/XML/YAML/Markdown/logs/source code), and common office/e-book formats (DOC/XLS/PPTX/ODT/ODS/EPUB). Non-text assets are discoverable by filename and can be attached by the WhatsApp worker when a contact clearly asks for a matching item and that contact is allowed by `JARVIS_WA_FILE_CONTACTS`. GIFs are converted to WhatsApp-compatible animated MP4s when `ffmpeg` is available; otherwise the original GIF is sent as a document. Video and audio assets use the bridge's native media send path. Uploads are limited to 25 MiB. This is the local Knowledge Hub interface; its document search is separate from ordinary JARVIS chat unless you explicitly use the relevant integration.

## Shell aliases

The installer adds these aliases to `~/.bashrc` in a managed block and avoids adding a duplicate block on repeated installs.

| Alias | What it does |
|---|---|
| `jarvis` | Start the terminal UI |
| `jarvis-cli` | Start the plain CLI |
| `wa` | Start the WhatsApp bridge in the background |
| `omni` | Start the OmniRoute daemon |
| `rag` | Start the local knowledge hub in the background |

After the first install, load aliases in your **current** Termux shell:

```bash
source ~/.bashrc
```

New Termux shells normally load `~/.bashrc` automatically. A script cannot change the parent shell that launched it, so the installer cannot make aliases instantly appear in that already-open shell without this command.

## Localhost services and ports

These services bind to loopback and are intended for use **on the Android device itself**, not directly from other devices on Wi-Fi. A URL will not respond until its service is running.

| Service | Local URL | What it is for |
|---|---|---|
| Knowledge Hub | [http://127.0.0.1:8766](http://127.0.0.1:8766) | Local document upload/search UI |
| WhatsApp bridge | [http://127.0.0.1:23841/status](http://127.0.0.1:23841/status) | JSON connection status for the linked WhatsApp session |
| OmniRoute | [http://127.0.0.1:20128](http://127.0.0.1:20128) | Local API base; not a web dashboard |
| JARVIS HTTP bridge (optional) | [http://127.0.0.1:21339/health](http://127.0.0.1:21339/health) | Health endpoint for the optional HTTP API |

You can use `localhost` in place of `127.0.0.1` for these URLs.

### Optional JARVIS HTTP API

Start the API in a separate Termux session:

```bash
python jarvis_http_bridge.py
```

It listens on `127.0.0.1:21339`. `GET /health` reports service health. API requests to `POST /chat` and `GET/POST /screen` require the `X-Token` header to match `JARVIS_HTTP_TOKEN` in your local `.env`. The chat request body is JSON such as:

```json
{"command": "show battery status"}
```

The `/screen` routes accept screen-layout data for integrations. Do not expose this bridge to a public interface or share the token: it can trigger actions through JARVIS.

## AI provider services

- `omni` starts the OmniRoute daemon, which prints its API base URL (`http://127.0.0.1:20128`). JARVIS provider configuration uses `OMNIROUTE_BASE_URL` and `OMNIROUTE_API_KEY`.
- Groq handles fast responses and the primary tool loop. OmniRoute handles complex reasoning, shell planning, and autonomous task planning. Both must be configured for the full routing architecture. If OmniRoute fails to start, check `omniroute.log` and verify the local endpoint before relying on complex tasks.

## Project architecture and source map

The Termux runtime is consolidated into four entrypoints: `jarvis.py` embeds the Python application modules with preserved package namespaces and runs the CLI; `jarvis.js` contains the Baileys WhatsApp bridge and OCRia worker; `jarvis.sh` manages shell services; and `jarvis` is the main controller. Voice/vision checkpoints, native worker binaries, npm/WASM packages, configuration, credentials, databases, and user data remain external. The modular Python files are retained as build-time source and backup; the runtime imports the embedded copies from `jarvis.py`, not separate Python application files.

| Path | Responsibility |
|---|---|
| `jarvis` | Main Termux controller: CLI, rich UI, float mode, service startup, status, and tests. |
| `jarvis.py` | Self-contained Python runtime; embeds application modules and starts the interactive CLI. |
| `jarvis.js` | Single JavaScript runtime for the Baileys bridge and OCRia worker. |
| `jarvis.sh` | Single shell service controller. |
| `build_monolith.py` | Build-time generator for the namespaced Python runtime; not required for normal execution. |
| `core/` | Main `Jarvis` reasoning client and multi-agent discussion coordination. |
| `automation/command_dispatcher.py` | Parses explicit commands and coordinates abilities, search, autonomous execution, messaging, and scheduled work. |
| `agents/` | Fast agent, autonomous execution loop, provider adapters for Groq and OmniRoute. |
| `routing/` | Discussion topic classification, model registry/pool, and fast-tool routing helpers. |
| `android/` | Android app aliases and device actions, shell execution, process/system inspection, and risky-command approval guard. |
| `agents/fast_agent.py` (`JARVIS_ABILITIES`) | Declarative in-memory abilities registry used by the dispatcher and reasoning layer. |
| `memory/` | Personal/project memory, conversation history, episodes, and SQLite-backed storage under local runtime data. |
| `automation/` | Command dispatch, persistent background jobs, and timezone-aware scheduled automations. |
| `search/` | Normalized multi-provider search, web-engine/community providers, Tor transport, and adaptive deep-research crawling. |
| `messaging/` | Android contact lookup, Gmail IMAP/SMTP, WhatsApp orchestration, and WhatsApp-related helpers. |
| `whatsapp/` | Node.js Baileys bridge, package manifest, and local WhatsApp session integration. |
| `monitoring/` | System telemetry, notifications, alerts, notification ingestion, and watchers. |
| `voice/` | Optional OpenWakeWord listener, Whistle speech recognition through the Needle ARM64 runner, audio handling, and TTS components. |
| `knowledge_hub/` | Local Flask document library with SQLite full-text search, supported document extraction, and an upload/search page. |
| `jarvis_http_bridge.py` | Optional token-protected localhost HTTP bridge for chat and transient screen-state data. |
| `jarvis_bridge.py`, `jarvis_web.py`, `web/`, `web-ip.py` | Additional bridge/web entry points and web assets; these are separate from the default terminal workflow. |
| `osint/` | Pluggable OSINT adapters, registry/team orchestration, and result formatting. Optional dependencies are listed separately. |
| `workers/` | Worker registry and adapters for supported external/local coding or task workers, including OpenCode and OWL integration points. |
| `tools/` | Tool registry with argument-contract validation, skill loading, progress reporting, and MCP client integration. |
| `skills/` | Bundled operational and interface-design skill instructions. |
| `scripts/` | Voice test, app-inventory capture, and publishing checks. |
| `install.sh`, `setup`, `jarvis_env.py` | Termux installation, guided configuration, and environment loading. |
| `requirements*.txt`, `packages/` | Core and optional Python dependency lists plus Node package metadata. |

### Request and service flow

1. The CLI/UI receives typed input; the optional voice listener can place a recognized command into the same application flow when its dependencies and model files are available.
2. `CommandDispatcher` handles explicit slash commands and deterministic local abilities, and initializes the search hub, deep-search engine, local AI adapter, fast agent, autonomous agent, and scheduler.
3. The fast agent uses the configured Groq API for fast model requests and can use configured provider fallbacks and registered tools. The core reasoning client uses the configured OmniRoute-compatible endpoint. Actual route selection depends on the request, provider configuration, and service availability.
4. Device actions are implemented through the Android/Termux layer. Risky shell operations are gated by the command guard by default; this guard is a safety check, not a sandbox.
5. Persistent memory and job/automation state are stored in local runtime data. Gmail and WhatsApp require separately configured credentials/session state; the WhatsApp manager talks to the local Baileys bridge.

### Dependency boundaries

- **Core:** `requirements.txt` contains the primary Python runtime dependencies.
- **Voice:** `requirements-voice.txt` lists optional wake-word/audio packages. The installer’s `--with-voice` option downloads the Needle ARM64 runner and Whistle model. Python audio dependencies can be platform-sensitive on Android; voice is not required for typed interaction.
- **OSINT:** `requirements-osint.txt` contains additional optional packages for selected OSINT integrations; some adapters may have their own external tool/runtime requirements.
- **WhatsApp:** `whatsapp/package.json` and its lockfile define the Node.js Baileys bridge dependencies.
- **Configuration:** `.env.example` documents provider and integration variables. Use `jarvis-setup` for guided setup; the real `.env`, account credentials, contact lists, authentication sessions, and runtime databases must remain local.

### Review and verification scope

This README describes the tracked source layout and intended integration boundaries. It does not imply that every optional provider, native Android action, external worker, or account integration has been exercised on every device. Installation success and runtime behavior depend on Termux packages, Android permissions, network access, valid credentials, model files, and optional services. Use the troubleshooting section below to verify each configured integration on the target device.

## Local regression checks

Run the Phase 1 syntax scan and deterministic regression tests before trying new features:

```bash
python scripts/smoke_test.py
# Or run only the unit tests:
python -m unittest discover -s tests -v
```

These checks are local-only: they do not call Groq, OmniRoute, or other providers, and they do not launch apps or send messages. The tests cover app-name normalization, aliases, nickname resolution, and safe handling of ambiguous matches. They do not replace live checks of Android permissions, microphone capture, or configured providers.

## Troubleshooting

Check the current configuration and required tools:

```bash
jarvis-setup --status
```

Useful checks:

- **Missing API keys:** run `jarvis-setup keys`.
- **Gmail login fails:** use a Google App Password, confirm 2-Step Verification and IMAP access, and rerun `jarvis-setup gmail`.
- **WhatsApp is offline:** check `http://127.0.0.1:23841/status`, then run `jarvis-setup whatsapp` if linking is needed. Inspect `data/whatsapp_bridge.log` if present.
- **OmniRoute is offline:** run `omni` and inspect `~/jarvis/omniroute.log`.
- **A port is not responding:** confirm the service is running and listening on the documented port.
- **Termux API actions fail:** install the Termux:API Android app and Termux package, grant the requested Android permissions, and test the relevant `termux-*` command directly.
- **Optional voice setup fails:** use the text interface first; check microphone permission, the model file and native dependency availability before troubleshooting voice packages.

## Data and privacy notes

- Conversation/memory data, logs, local document indexes, and WhatsApp message/session data may contain personal information. Keep the device secure.
- `.env`, contact files, WhatsApp authentication and runtime data are intended to stay local and are git-ignored.
- Gmail uses IMAP/SMTP with an App Password.
- The HTTP bridge requires an `X-Token` header for protected routes and binds to localhost only.


## Mission memory and diagnostics

JARVIS includes local mission history analysis alongside its task executor and Skill Forge. It inspects saved task JSON records without making an AI/API request.

```text
/agent insights
/agent learn
/agent diagnose task-1234abcd
/agent recall battery
```

- **Insights** summarizes saved task outcomes and recurring failed-step commands.
- **Diagnose** explains the recorded state of a task, including its failed step and result.
- **Recall** searches prior goals, commands, and results on-device.
- These commands are read-only. They do not execute, resume, or automatically retry a task.
- A task marked completed means the executor finished its steps; it is not independent proof that an external side effect occurred.
- Sensitive-looking key/token/password values are redacted in displayed snippets, but keep local task data private.

The Skill Forge can turn a successfully completed workflow into a reusable local skill:

```text
/skill help
/skill list
/skill suggest
/skill save task-1234abcd as device-check
/skill show device-check
/skill run device-check
```

Saving a skill requires a completed task. Running one creates a fresh task and uses the normal dispatcher and its existing safeguards.


## Message personality and multi-skill installation

Configure the wording JARVIS uses for WhatsApp drafts and automatic replies:

```bash
jarvis-setup message_style
```

Choose **mirror**, **casual**, **Gen Z**, **friendly**, or **formal**; set a preferred language such as English or Hinglish; and optionally give examples of your normal phrasing (for example, `damnnn, gng`). These preferences are stored in the local `.env` file. The style is a default, not a blind rule: when you explicitly request professional wording or the context calls for a teacher/employer/official message, serious matter, apology, or formal request, JARVIS switches to respectful formal language. It should not force slang into every message. The same policy is used by outbound WhatsApp drafting and the direct-message auto-reply worker.

Install multiple Agent Skills from a GitHub repository or a folder containing multiple `SKILL.md` files:

```bash
python skills/multi_install.py https://github.com/owner/repository --list
python skills/multi_install.py https://github.com/owner/repository
python skills/multi_install.py https://github.com/owner/repository/tree/main/path/to/skills
```

The installer discovers all `SKILL.md` files in the selected repository/folder, lists them, and asks before installing the set. Add `--yes` only when you intentionally want non-interactive installation. It installs each skill into its own folder under `skills/`, refuses to overwrite existing folders, and does not execute installed skill content. Review skills from unfamiliar sources before using them. The installer downloads each discovered skill folder, including its `SKILL.md` and supporting files, with per-file/total-size limits. It does not execute installed skill content.


## Live Android Screen Cast

JARVIS now includes a live-stream receiver and an Android companion app source project in [`android-screen-cast/`](android-screen-cast/README.md). The companion uses Android's visible MediaProjection consent flow to stream continuous frames into Termux over localhost, and an optional Accessibility Service provides UI actions. JARVIS keeps frames in RAM and analyzes the latest frame on request through the configured OmniRoute vision-capable model to avoid sending a model request for every video frame. See the companion README for build, permission, HTTP API, and device-test instructions.


## Automatic live updates

JARVIS checks `origin/main` for new commits every 10 seconds by default while its CLI, Float mode, or full-screen UI is running. The watcher only fetches Git metadata in the background. When an update is available, JARVIS waits until the current response/speech task is idle, checks that local tracked files are unchanged and that no untracked file would be overwritten, then fast-forwards `main` and syntax-checks changed Python files. A successful update triggers a controlled process re-exec so Python imports and services load the new code; the conversation UI may briefly reconnect.

This is automatic live updating, not unsafe in-place replacement of Python modules while they are executing. Updates are applied from `main` only, so feature branches and unmerged pull requests are never installed. Local edits, divergent commits, or conflicting untracked files defer the update rather than being overwritten. Update activity is logged to `data/auto_update.log`.

Configuration:
- `JARVIS_AUTO_UPDATE=0` disables automatic updates.
- `JARVIS_UPDATE_INTERVAL=10` changes the polling interval in seconds (minimum 5).


## Unified digital context and connected services

JARVIS now has a shared local event index, an owner-confirmed identity graph, and a central outbound-action policy. Service adapters can ingest events into SQLite while retaining service/thread boundaries; identity links are never guessed from matching names or phone numbers. Outbound actions fail closed unless explicitly requested or covered by a scoped low-risk opt-in. Sensitive or irreversible actions require owner approval.

The first live event adapter is WhatsApp. The existing social connector continues to support the provider-approved feed and publishing operations documented by `social_accounts`; it does not imply Instagram personal-DM access. Instagram messaging requires an eligible Meta account, approved app permissions and a configured webhook/adapter before it can be enabled. Background sync and additional adapters must be configured per provider and are not silently activated by this foundation.


**12 December 2026 native Android integration update:** added an on-device identity/context graph encrypted with Android Keystore AES-GCM; a bounded declarative JSON skill-workflow runner (read-only actions only, no arbitrary scripts); an explicitly registered remote MCP Streamable-HTTP client (public HTTPS only, no stdio or process execution); opt-in Gmail unread notifications scheduled through WorkManager at no more than one check per 15 minutes; optional local Tor SOCKS routing for web search/page fetch only; and a six-hour persistent search-result cache. The Android app retains its HUD and floating assistant rather than the six-window desktop workspace. Private-person phone/username OSINT and unrestricted script/process execution remain excluded. These integrations are native Kotlin/Android and do not add a Termux dependency.


The Android source branch was refreshed after the December 12 integration note. The release workflow verifies that it builds the latest archived Android source before replacing the one-click APK asset; a stale build is not published.


### APK build fix
The Android release workflow builds from `archive/android-app-source-2026-12-08`; it runs the Android unit tests and validates the APK before updating the `android-latest` release asset.
