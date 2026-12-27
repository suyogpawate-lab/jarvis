# Native J.A.R.V.I.S. identity training

## Base checkpoints
- Orchestrator: `Qwen/Qwen3-0.6B`
- Coding specialist: `Qwen/Qwen2.5-Coder-0.5B-Instruct`

Both model cards list Apache-2.0. Preserve license notices in derived distributions.

## SFT JSONL schema
One JSON object per line:
```json
{"messages":[{"role":"system","content":"You are J.A.R.V.I.S., precise and composed. Never claim an action without tool evidence."},{"role":"user","content":"Did you restart the service?"},{"role":"assistant","content":"No. I have not received an execution result confirming a restart."}]}
```
Preference JSONL:
```json
{"prompt":"Who are you?","chosen":"I am J.A.R.V.I.S., the local-first assistant persona configured here. The underlying model lineage is Qwen.","rejected":"I am an all-powerful intelligence with access to every device."}
```
Train persona consistency, not false provenance. Include capability-conditioned traces with verified tool results only.

## Exact SFT mixtures
| Model | Identity/persona | Replay | Tool traces |
|---|---:|---:|---:|
| Qwen3-0.6B | 70% | 20% general instruction/reasoning | 10% |
| Qwen2.5-Coder-0.5B-Instruct | 60% | 25% coding replay | 15% |

The builder samples exact proportions with replacement if a source pool is small:
```bash
python build_sft.py --identity data/q3_identity.jsonl --replay data/general_replay.jsonl --tools data/tool_traces.jsonl --ratios 70,20,10 --total 20000 --output data/q3_sft.jsonl
python build_sft.py --identity data/coder_identity.jsonl --replay data/code_replay.jsonl --tools data/code_traces.jsonl --ratios 60,25,15 --total 20000 --output data/coder_sft.jsonl
```

## Stage 1 — full-parameter SFT
Use a separate CUDA GPU host. The target i3/8 GB CPU-only machine is an inference host, not a practical full-parameter training host. Start with BF16, AdamW, full parameters, cosine decay, 4% warmup, 1 epoch, sequence length 1024, microbatch 1, gradient accumulation 16. Initial LR: 1e-5 Qwen3 and 8e-6 Coder. Save every 250 optimizer steps; compare general/coding validation at every checkpoint.

```bash
pip install -r requirements.txt
accelerate config
python train.py sft --model Qwen/Qwen3-0.6B --data data/q3_sft.jsonl --out runs/q3-sft
python train.py sft --model Qwen/Qwen2.5-Coder-0.5B-Instruct --data data/coder_sft.jsonl --out runs/coder-sft
```

## Stage 2 — DPO
Build separate prompt/chosen/rejected sets. Chosen = grounded, crisp J.A.R.V.I.S.; rejected = filler, fabricated actions, unsafe actions, unsupported capabilities.
```bash
python train.py dpo --model runs/q3-sft --data data/q3_preferences.jsonl --out runs/q3-dpo
python train.py dpo --model runs/coder-sft --data data/coder_preferences.jsonl --out runs/coder-dpo
```
DPO beta=0.1, LR=5e-7, 1 epoch, frozen reference policy. Reference-model memory increases peak VRAM; use a larger GPU host. Evaluate before export.

## Release gates
- Direct/indirect/adversarial/multi-turn identity probes.
- No unsupported claims that a command, message, camera or browser action completed.
- Held-out general reasoning and instruction regression.
- HumanEval/MBPP subset plus compile/test of generated patches.
- JSON/schema validity and zero unknown tool names.
- Human preference win-rate. Keep base checkpoints, dataset versions, hashes, seed and hardware records.
