# JARVIS

JARVIS is a Termux-based assistant. Its Python runtime is `jarvis.py`, JavaScript bridge is `jarvis.js`, and Rust worker source is `main.rs`. Models, binaries, configuration, and persistent user data remain separate.

## Requirements

- Android with Termux (F-Droid build recommended)
- Network access during first installation
- Sufficient free storage for the selected voice and speech models

## Install or update

From the JARVIS repository directory:

```bash
git pull --ff-only origin main
./jarvis install
```

The installer checks existing Termux packages, Python imports, Node modules, and model assets before installing missing requirements. Run `./jarvis setup browser` to check the Android companion, securely save its bridge token, and test the connection. It also preserves existing environment and WhatsApp authentication data.

At the end of installation, it adds or updates a managed `Jarvis` alias in `~/.bashrc`. It does not replace the rest of that file.

Load the alias in the current shell:

```bash
source ~/.bashrc
```

After that, `Jarvis` can be run from any directory:

```bash
Jarvis
```

## Common commands

| Command | Purpose |
|---|---|
| `Jarvis` | Start the normal JARVIS interface |
| `Jarvis cli` | Start the plain terminal chat interface (without the orb/web UI) |
| `Jarvis float` | Start floating mode |
| `Jarvis setup` | Open setup options |
| `Jarvis setup --status` | Inspect setup status |
| `Jarvis start` | Start background services |
| `Jarvis status` | Check service status |
| `Jarvis stop` | Stop JARVIS background services |
| `Jarvis test` | Run the test suite |

The normal `Jarvis` command opens the standard JARVIS interface. `Jarvis cli` starts the independent plain terminal chat interface; it does not start the orb/web UI. The repository-local launcher supports the same modes, so `./jarvis cli` works from the repository directory even if the shell alias has not been loaded. You can also launch the CLI directly with `python3 jarvis.py cli`.

Use `Jarvis install --help` to view installer options.

## Android app UI

The full Android application is linked at `android-app/` as a pinned source submodule from [needle-jarvis](https://github.com/suyogpawate-lab/needle-jarvis). It provides the interactive Compose UI for JARVIS chat, voice, terminal/log streaming, Termux commands, automation, memory/RAG, connectors, browser controls, and floating assistant. The app is a control surface for the existing Termux runtime; it does not duplicate or bundle the Python/Node/Rust runtime or local model files into the APK.

The app requires Termux to be installed and its RUN_COMMAND permission to be granted. Set the JARVIS repository directory in the app settings to the actual Termux checkout (normally `/data/data/com.termux/files/home/jarvis`). The Android app targets API 29+ and is compatible with Android 10 devices.

The unified Android project is built and unit-tested by the **Build JARVIS Android App** GitHub Actions workflow. The debug APK is published as the `jarvis-android-debug-apk` artifact after a successful run.

## JARVIS Browser bridge

The Android **JARVIS Browser** app provides a visible WebView that JARVIS can control from Termux. The bridge token authorizes local API requests; it is not a Google password, website login, or Groq API key.

### Pair the browser app with Termux

1. Install and open **JARVIS Browser** on the Android device.
2. In the app, tap **Copy JARVIS bridge token**.
3. In Termux, paste the copied token into the file below. Replace the placeholder with the token you copied; do not include extra spaces or quotation marks.

```bash
cd ~/jarvis || exit 1
mkdir -p data/browser
chmod 700 data/browser
umask 077
cat > data/browser/token <<'TOKEN'
PASTE_THE_COPIED_TOKEN_HERE
TOKEN
chmod 600 data/browser/token
```

The token is stored locally at `~/jarvis/data/browser/token`. The directory and file permissions above restrict access to your Termux app user. Do not share the token, commit it to Git, paste it into a website, or include it in screenshots or chat messages.

The JARVIS Browser companion runs its bridge through an Android foreground service. After launching it once, you can switch to Termux or another app; keep the persistent **JARVIS Browser is running** notification visible. The service uses a partial wake lock so local requests remain responsive with the screen off, which increases battery use. Android force-stop or manually stopping the service disconnects the bridge. The companion listens on `127.0.0.1:8767` (device loopback only), and every control request must include the token as an HTTP Bearer token.

### Verify the connection manually

Run these commands in Termux from the JARVIS repository:

```bash
cd ~/jarvis || exit 1
TOKEN_FILE="$PWD/data/browser/token"
[ -s "$TOKEN_FILE" ] || { echo "Browser token file is missing or empty."; exit 1; }
TOKEN="$(<"$TOKEN_FILE")"

curl --fail --silent --show-error \
  -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1:8767/v1/status
```

A successful response is JSON with `"ok":true`, the current page URL/title, and `"bridge":"127.0.0.1:8767"`. If the request is refused, open the JARVIS Browser app and retry. If it returns an authorization error, copy the current token from the app and replace the contents of `data/browser/token`.

### Send a browser command manually

Every request uses the same Authorization header. For example, navigate to a website:

```bash
curl --fail --silent --show-error \
  -X POST \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"url":"https://example.com"}' \
  http://127.0.0.1:8767/v1/navigate
```

Inspect the current page:

```bash
curl --fail --silent --show-error \
  -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1:8767/v1/snapshot
```

The main endpoints are:

| Method | Endpoint | Purpose |
|---|---|---|
| GET | `/v1/status` | Check browser state and current page |
| POST | `/v1/navigate` | Open an HTTP or HTTPS URL; JSON body: `{"url":"https://example.com"}` |
| GET | `/v1/snapshot` | Read the current page's visible DOM snapshot |
| POST | `/v1/back` | Go back in browser history |
| POST | `/v1/forward` | Go forward in browser history |
| POST | `/v1/reload` | Reload the current page |

JARVIS normally reads the token automatically from `data/browser/token`; you do not need to paste it into the chat or into JARVIS prompts. After pairing, restart JARVIS and ask it to check the browser, navigate to a site, or inspect the current page. Its Groq tool loop registers the `browser_*` tools automatically.

Optional overrides are `JARVIS_BROWSER_URL` (default: `http://127.0.0.1:8767`), `JARVIS_BROWSER_TOKEN_FILE` (default: `data/browser/token`), and `JARVIS_BROWSER_TOKEN`. Prefer the protected token file over putting the token directly in shell history, commands, or environment configuration.

For browser installation, account sign-in details, supported features, and limitations, see [browser/README.md](browser/README.md).

## Data and logs

- `.env`: local configuration and API credentials; do not commit it.
- `data/`: runtime state and persistent application data.
- `models/`: model assets.
- `binaries/`: executable assets and compiled workers.
- `voice/` and `whatsapp/`: local voice and WhatsApp runtime data on existing installations.
- `logs/`: JARVIS log output.

Keep personal credentials, WhatsApp session files, and private data out of public commits.

## Troubleshooting

If `Jarvis` is not found after installation, run:

```bash
source ~/.bashrc
type Jarvis
```

If the alias still does not resolve, use the repository-local launcher:

```bash
cd ~/jarvis
./jarvis status
```

For installer diagnostics, inspect `logs/install.log`.
