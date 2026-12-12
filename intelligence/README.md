# JARVIS local visual perception

JARVIS uses one persistent local Cactus Mirage worker for live Android screen perception and multimodal document ingestion.

## Screen capture and control

The Android screen-cast receiver provides fresh, in-memory frames. OCRia Nano 1.5 extracts visible text/layout while Mirage describes scenes, objects, spatial relations and events. Both run locally and sequentially; only their bounded text outputs and a fresh Accessibility hierarchy are passed to Groq for reasoning. Raw screen pixels are not uploaded or persisted.

For Android screen control, Accessibility is the authoritative source of actionable element indexes. Mirage detections are visual evidence only; they are never treated as click coordinates. The controller validates one action, executes it through the existing Accessibility service, and checks a fresh post-action hierarchy. Consequential actions remain blocked by the generic controller.

## RAG: OCRia Nano 1.5 + Mirage

OCRia Nano 1.5 (through the LiteParse WASM worker) extracts document text, multilingual OCR, layout and tables. Mirage adds scene descriptions, objects, visible text, spatial relations and events for image imports and, when Poppler is installed, up to eight rendered PDF pages. The merged textual representation enters the existing chunking, SQLite FTS5 and BM25 retrieval pipeline.

The Termux installer provisions Node.js/LiteParse, Python Pillow and Poppler when available. Mirage uses the existing native worker/model under `~/jarvis-microvision/cactus-runtime` by default; Knowledge Hub does not download a second model copy. Override paths with:

- `JARVIS_MIRAGE_DIR`
- `JARVIS_MIRAGE_WORKER`
- `JARVIS_MIRAGE_MODEL`

Mirage is lazy and persistent. OCRia and Mirage inference are serialized during ingestion to bound peak memory. If Mirage is unavailable, OCRia and the existing Tesseract/searchable-PDF fallbacks continue to work.

## Privacy and memory behavior

Live frames and Accessibility snapshots are ephemeral. Imported document text and visual descriptions are indexed in the user's local Knowledge Hub database. No raw live screen frame is sent to a remote vision endpoint.
