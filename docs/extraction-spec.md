# Local extraction stage — specification

Status: agreed 2026-11-30, in implementation on branch `feature/local-extraction`.

## Goal

Quanta gets a first pipeline stage, **extraction**, that turns every supported file in the
watched folder into a plain-text/Markdown file (`<name>.<ext>.quanta.txt`). Scans and photos are
read by a **local vision model** (Ollama), not classic OCR. The extracted text is also stored in
Postgres for fast full-text search, and the existing indexing stage (summary, tags, embeddings)
consumes the extracted text instead of running Tika itself.

The `.quanta.txt` files are a durable product of their own: another AI can use them later
without Quanta.

Pipeline: **extract → index**. Both stages can run independently (config flags).
The OpenAI provider stays available; with the Ollama setup nothing leaves the machine.

## Hardware target

Reference machine: RTX 3060 Laptop, 6 GB VRAM, 16 GB RAM.

- Default vision model: `qwen3-vl:4b-instruct` (fallback `qwen2.5vl:3b`), configurable.
  Do NOT use the plain `qwen3-vl:4b` tag: it is a thinking model that ignores `think:false` on current Ollama
  and spends its whole output budget on thinking, returning empty content. The vision model runs with
  `model-options.num-ctx=8192` and `num-predict=4096` (image tokens share the context with the output).
  Blank answers fail the file (`vision model returned no text`); truncated answers get a trailing `[truncated]` line.
- The vision model does not fit in VRAM together with the other models → extraction runs as its own stage over all pending files,
  then indexing runs (chat + embedding models alternate, `OLLAMA_MAX_LOADED_MODELS=2` avoids reloads). Ollama must not pin all models in memory (no `OLLAMA_KEEP_ALIVE=-1`, no
  `ollama run` preloading).
- Images are downscaled before sending (default max long edge 1600 px) to bound VRAM/tokens.
- Expected throughput is roughly 10–30 s per page → the first run over a large archive takes
  days. Extraction must be resumable (per-file commit), process **newest files first**, and
  report progress.

## Configuration (`quanta.extraction.*`)

| Property | Default | Meaning |
|---|---|---|
| `quanta.extraction.enabled` | `true` | Run the extraction stage |
| `quanta.indexing.enabled` | `true` | Run the indexing stage |
| `quanta.extraction.output-mode` | `MIRROR` | `MIRROR` or `SIDECAR` |
| `quanta.extraction.mirror-path` | — (required in MIRROR) | Root of the mirror folder, must not be inside the watched folder |
| `quanta.extraction.max-image-edge` | `1600` | Downscale limit in px |
| `quanta.extraction.pdf-render-dpi` | `200` | DPI for rendering PDF pages without usable text layer |
| `quanta.extraction.pdf-min-text-chars` | `50` | Minimum chars on a page for its text layer to count as usable |
| `quanta.extraction.max-file-size-mb` | `200` | Larger files are skipped |
| `quanta.extraction.max-deletion-ratio` | `0.5` | Deletion guard: if more than this share of tracked sources (and more than 10 files) vanished, or the walk found no files while rows exist, the sync step skips all deletions (rows, outputs, orphan outputs, empty dirs), logs an ERROR and sets `deletionsSkipped` in the run summary. Set `1.0` temporarily to confirm a real mass deletion |
| Vision model | `quarkus.langchain4j.ollama.vision.chat-model.model-name=qwen3-vl:4b-instruct` | Named langchain4j model `vision`; OpenAI profile maps it to `gpt-4o-mini` |

Env var equivalents in Docker: `QUANTA_EXTRACTION_OUTPUT_MODE`, `QUANTA_EXTRACTION_MIRROR_PATH`, …

## Output location

- **MIRROR (default):** `<mirror-path>/<path relative to watched root>.quanta.txt`, same folder
  structure as the originals. In this mode the watched folder can be mounted read-only.
- **SIDECAR (optional):** `<original>.quanta.txt` next to the original.
- Name keeps the original extension: `scan.pdf` → `scan.pdf.quanta.txt`.

### Keeping it in sync

- Source deleted → its `.quanta.txt` and DB rows are deleted.
- Source renamed/moved (same SHA-256 found at a new path while the old path is gone) → the
  `.quanta.txt` is moved and DB rows are re-keyed; **no re-extraction**.
- Orphan cleanup: any `.quanta.txt` (mirror root, or next to originals in SIDECAR mode) whose
  source no longer exists is deleted, and empty mirror directories are removed.
- **Safety:** Quanta only ever deletes or overwrites `.quanta.txt` files that carry its front
  matter (`quanta-source:`). Originals are never modified.

## File format

```
---
quanta-source: invoices/2024/scan.pdf
quanta-source-sha256: <hex>
quanta-method: vision | pdf-text | mixed | tika | image-description
quanta-model: qwen3-vl:4b-instruct
quanta-extracted-at: 2026-11-30T12:00:00Z
---
<!-- page 1 -->
...Markdown body...
<!-- page 2 -->
...
```

- Body is Markdown (tables kept as Markdown tables). Page markers only for multi-page sources.
- Text stays in the document's language (mostly German, also English); never translated.

### Manual edits

The DB stores the SHA-256 of the file exactly as Quanta wrote it. If the file on disk differs,
it was edited by hand: Quanta **never overwrites it**, and the edited body becomes the text
used for DB/search/indexing. If the source also changed, the record is flagged `CONFLICT` and
logged; the manual file stays untouched.

## What gets extracted how

| Files | Method |
|---|---|
| Images: jpg, jpeg, png, tif/tiff (all pages), bmp, gif, webp | Vision model |
| PDF | Per page: text layer if usable (≥ `pdf-min-text-chars` meaningful chars), otherwise render page → vision model. Result method `pdf-text`, `vision` or `mixed` |
| Office / text: doc, docx, xls, xlsx, ppt, pptx, odt, ods, odp, rtf, txt, md, csv, html, htm, xml, json, eml, msg, epub | Tika, also written as `.quanta.txt` |
| HEIC, archives, executables, media, everything else | Skipped (status `UNSUPPORTED`) |

Always ignored: `*.quanta.txt`, hidden files and directories (name starts with `.`), the mirror
folder if it lies under the watched root (config error, logged), files over the size limit.

### Vision prompt behavior

One call per image/page. The model transcribes all readable text faithfully in the original
language as Markdown, with no commentary, marking illegible parts as `[?]`. If the image contains
no meaningful text (e.g. a holiday photo), it answers `NO_TEXT:` followed by a one-sentence
description in German; such files get method `image-description` and the description as body.

## Database

New table `extraction` (one row per source file):

`source_path` (PK, absolute), `relative_path`, `content_sha256`, `output_path`, `method`,
`model`, `status` (`DONE`, `FAILED`, `UNSUPPORTED`, `SKIPPED`, `CONFLICT`), `error`,
`page_count`, `extracted_at`, `written_sha256`, `text` (TEXT), `source_last_modified`.

Full-text search: GIN expression index over
`to_tsvector('german', text) || to_tsvector('english', text)` (created at startup with
`CREATE INDEX IF NOT EXISTS`). `file_metadata` gets `content_sha256` so indexing also works by
hash.

## Indexing stage changes

- Runs after extraction, over `extraction` rows with status `DONE`/manual-edited whose hash
  differs from what `file_metadata` last indexed. Uses the extracted text, not Tika.
- Text passed to the summarizer/tagger is truncated to a safe length (small local chat model).
- Deleted sources: `file_metadata` row and its embedding are removed.
- Implementation notes: indexing requires extraction rows (no Tika fallback; a startup warning is logged if
  extraction is disabled but indexing enabled). Indexing is triggered by the `ExtractionRunFinished` event
  (scheduler tick and manual runs alike); with extraction disabled the tick runs indexing directly.
  Text for summarizer/tagger/embedding is truncated to 12000 chars. A renamed source (same hash, new path)
  moves its `file_metadata` row (summary/tags kept, no LLM call) and re-embeds under the new path, because the
  stored embedding segment holds the path. The Docker build passes `QUARKUS_PROFILE` because the LLM
  provider is a build-time property.

## Search

- New `GET /searchFullText?q=` — Postgres full-text search, ranked (`ts_rank`), returns the
  usual `FileMetadataDto` list.
- `GET /searchFiles` becomes hybrid: full-text hits first, then semantic hits, de-duplicated.

## Operations

- Scheduler: one run every 10 min (as today); a run that is still busy is not started twice.
- `POST /extraction/run` triggers a run; `GET /extraction/status` returns counts per status, the
  file currently processed, and progress of the current run.
- Docker: the Ollama init pulls the vision model; the documents volume is mounted read-only in
  mirror mode; the mirror folder is its own volume.

## Out of scope for now

HEIC support, handwriting-specific models, a frontend view for extraction status, a second
verification pass for low-confidence pages.
