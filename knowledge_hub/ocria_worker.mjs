import fs from "node:fs";
import readline from "node:readline";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const wasmPath = require.resolve("@llamaindex/liteparse-wasm/liteparse_wasm_bg.wasm");
const { initSync, LiteParse, OcriaNano } = await import("@llamaindex/liteparse-wasm");

initSync({ module: fs.readFileSync(wasmPath) });
const ocria = await OcriaNano.fromUrl({ verify: true });
const parser = LiteParse.withOcriaNano(
  { ocrEnabled: true, outputFormat: "markdown", numWorkers: 1 },
  ocria
);

process.stdout.write(JSON.stringify({ ready: true }) + "\n");
const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
for await (const line of input) {
  try {
    const request = JSON.parse(line);
    const bytes = new Uint8Array(fs.readFileSync(request.path));
    const result = await parser.parse(bytes);
    process.stdout.write(JSON.stringify({ ok: true, text: result.text || "" }) + "\n");
  } catch (error) {
    process.stdout.write(JSON.stringify({
      ok: false,
      error: String(error?.message || error).slice(0, 500)
    }) + "\n");
  }
}
