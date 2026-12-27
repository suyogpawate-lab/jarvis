# J.A.R.V.I.S. Linux runtime

A separate Debian/Linux deployment target; the existing Android/Termux app is preserved.

## Target
- Intel i3 3rd generation, 8 GB DDR3, CPU-only.
- Offline-first. Only approved OmniRoute inference may send a task externally; web search is a separate explicit operation.
- Every text request enters Cactus Needle 3.
- Needle known tool -> deterministic Python. Complex task -> explicit AEGIS approval -> OmniRoute. Unknown/no-call -> local Qwen3-0.6B.
- Qwen2.5-Coder-0.5B-Instruct is a separately loaded, on-demand local coding specialist.
- Ollama requests use keep_alive=0. Never keep both small models resident.
- SQLite FTS5 memory; explicit writes; HMAC-chained audit log.
- Cactus Whistle STT, Silero VAD ONNX, OpenWakeWord is planned as a separate always-on listener, Phonon 6.8M English TTS, Cactus Mirage image understanding.
- Obscura is an optional desktop browser launch target. Do not claim Playwright/CDP automation unless the installed browser build exposes a verified CDP endpoint.

## Model IDs
Canonical Hugging Face IDs:
- Qwen/Qwen3-0.6B
- Qwen/Qwen2.5-Coder-0.5B-Instruct

Default Ollama tags:
- qwen3:0.6b
- qwen2.5-coder:0.5b

Verify tags with ollama show. If the exact coder tag is unavailable, convert/import the canonical Hugging Face Instruct checkpoint as GGUF. Never substitute Qwen2.5-0.5b.

## Install
Python core supports Debian 12+; current Obscura vendor desktop package requires Debian 13+ x86-64.
```bash
cd linux_jarvis
bash install-debian.sh
cp .env.example .env
chmod 600 .env
```
Install Ollama separately and pull the exact tags above. Then:
```bash
python -m pip install -e '.[voice,vision]'
cactus fetch
cactus download needle3
cactus download whistle
cactus download mirage
```
Cactus docs confirm the engine and model weights are cached on first use; use `cactus fetch` to pre-cache the engine and `cactus download <model>` for model weights. For offline deployment, copy the cache and set HF_HUB_OFFLINE=1. <https://github.com/cactus-compute/cactus/blob/main/llms.txt>

### Phonon 6.8M
The runtime CLI is a Rust binary, not a pip package:
```bash
sudo apt-get install cargo rustc
cargo install ptts --locked --features cli
ptts --model hf://gradium/phonon-6.8m-en --lang en "JARVIS voice test." -o /tmp/test.wav
```
The published Linux x86_64 binary targets x86-64-v3 (AVX2/FMA/F16C). A third-generation Intel i3 typically predates AVX2; build from source for the CPU or use another compatible runtime. Verify the exact CPU flags with `lscpu`. Phonon 6.8M is English-only and its weights are CC BY-NC 4.0 (non-commercial only). <https://github.com/gradium-ai/xn-ptts>

### Mirage limitation
Mirage provides image descriptions and text extraction, but its documented text reader supports Latin script. Keep a replaceable OCR backend for Devanagari and other non-Latin scripts; this build does not claim universal OCR. <https://github.com/cactus-compute/cactus/blob/main/llms.txt>

Obscura installation: follow the vendor's signed instructions at https://obscura.com/download/linux/ . This project only launches the installed browser.

## Run
```bash
jarvis-linux --check
jarvis-linux
```

## Security and limits
OmniRoute fails closed unless enabled, configured with a key, and approved interactively. Non-interactive services deny network submission. No memory/files/credentials/chat history are attached implicitly.
Systemd hardening does not automatically include Ollama in the same cgroup. Put all JARVIS processes and Ollama into jarvis.slice to measure a whole-stack 1 GB limit. 1 GB is an unverified target: local inference, browser and vision can exceed it. The software kill flag is not a hardware kill switch.

This is a CLI-first foundation, not a claim that the full product is finished. The orb is an adaptive 2D CPU prototype with one million logical point positions and a bounded per-frame draw sample, not the requested finished million-visible-particle WebGL/HUD. Full desktop control, face identity, expression/gesture detection, 3D spatial mapping, always-on wake-word microphone daemon, app connectors, emergency response and every specialist skill still need separate implementation and target-machine tests.

Training is in training/README.md. Full-parameter SFT+DPO is for a separate GPU host, not the i3/8 GB CPU-only target.
