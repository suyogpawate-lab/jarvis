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

The installer checks existing Termux packages, Python imports, Node modules, and model assets before installing missing requirements. It also preserves existing environment and WhatsApp authentication data.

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
