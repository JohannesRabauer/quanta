# Local extraction stage — specification

Status: implemented (agreed 2026-11-30, last checked against the code 2026-12-26).

## Goal

Quanta gets a first pipeline stage, **extraction**, that turns every supported file in the
watched folder into a plain-text/Markdown file (`<name>.<ext>.quanta.txt`). Scans and photos are
read by a **local vision model** (Ollama), not classic OCR. The extracted text is also stored in
Postgres for fast full-text search, and the existing indexing stage (summary, tags, embeddings)
consumes the extracted text instead of running Tika itself.

The `.quanta.txt` files are a durable product of their own: another AI can use them later
without Quanta.

Pipeline: **extract → index → cases** (the last one only if switched on, see [counterpart.md](counterpart.md)). The first two
can be switched off separately. Besides the watched folder, the inbox ([mail.md](mail.md)) is scanned in the same way.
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
- Images are downscaled before sending (default max long edge 1280 px) to bound VRAM/tokens.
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
| `quanta.extraction.max-image-edge` | `1280` | Downscale limit in px |
| `quanta.extraction.pdf-render-dpi` | `150` | DPI for rendering PDF pages without usable text layer |
| `quanta.extraction.concurrency` | `2` (Docker with Ollama: `1`) | Files extracted at the same time; keep equal to `OLLAMA_NUM_PARALLEL` |
| `quanta.extraction.pdf-min-text-chars` | `50` | Minimum chars on a page for its text layer to count as usable |
| `quanta.extraction.max-file-size-mb` | `200` | Larger files are skipped |
| `quanta.extraction.max-deletion-ratio` | `0.5` | Deletion guard: if more than this share of tracked sources (and more than 10 files) vanished, or the walk found no files while rows exist, the sync step skips all deletions (rows, outputs, orphan outputs, empty dirs), logs an ERROR and sets `deletionsSkipped` in the run summary. Set `1.0` temporarily to confirm a real mass deletion |
| `quanta.extraction.vision-max-consecutive-failures` | `5` | After this many consecutive vision-model failures on different files (HTTP 500 model errors), the remaining image/PDF files are postponed to the next run. `0` disables the rule. A single failing file never postpones anything |
| `quanta.extraction.vision-retry-repeat-penalty` | `1.3` | Ollama `repeat_penalty` of the one extra attempt for a page on which the model loops |
| `quanta.extraction.vision-retry-temperature` | `0.3` | Temperature of that extra attempt (the normal vision temperature is `0`) |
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
| PDF, and Illustrator `.ai` files with a PDF inside | Per page: text layer if usable (≥ `pdf-min-text-chars` meaningful chars), otherwise render page → vision model. Result method `pdf-text`, `vision` or `mixed` |
| Office / text: doc, docx, xls, xlsx, ppt, pptx, odt, ods, odp, rtf, txt, md, csv, html, htm, xml, json, eml, msg, epub, and more Office, OpenDocument and plain-text formats (`ExtractionRules`) | Tika, also written as `.quanta.txt` |
| zip | Not unpacked; the list of its entries is made searchable |
| No file extension | Recognised as PDF or image by the first bytes |
| HEIC, other archives, executables, media, everything else | Skipped (status `UNSUPPORTED`) |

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

- Scheduler: one run every `quanta.scan.every` (default 10 min); a run that is still busy is not started twice.
- `POST /extraction/run` triggers a run; `GET /extraction/status` returns counts per status, the
  file currently processed, and progress of the current run.
- Docker: the Ollama init pulls the vision model; the documents volume is mounted read-only in
  mirror mode; the mirror folder is its own volume.

## Failure handling, postponement and retries

**Per-file vs. service problems (vision).**
- *Looping output*: Ollama aborts a runaway prediction with HTTP 500 `{"error":"prediction aborted, token repeat
  limit reached"}`. The page is tried **once more** with a higher repeat penalty and a little temperature
  (per-request Ollama options, properties above). If it loops again, the file is recorded `FAILED` with a clear
  message (`vision model keeps repeating itself on this page ...`). langchain4j's own retry (default 2 extra
  attempts) is switched off for the vision model (`VisionModelCustomizer`), so deterministic errors are not
  repeated three times.
- *Other HTTP 500s whose body is a model error* (`{"error": ...}`) are per-file failures too (`FAILED`,
  `vision model failed on this page: ...`). They do **not** count as "service unavailable".
- *Real outages* — connection refused, unknown host, connect timeout, model not found, HTTP 502/503/504, a 500
  without a model-error body, or a 500 that names the runner/model state (failed to load, out of memory, runner
  terminated) — raise `VisionUnavailableException`. The existing rule applies: after an earlier success in the
  run two in a row (otherwise the first one) postpone all remaining image/PDF files to the next run (text files
  are still processed). Read/response timeouts remain per-file failures.
- *Many failures across files*: `quanta.extraction.vision-max-consecutive-failures` (default 5) consecutive
  per-file vision failures (no vision success in between) also postpone the remaining image/PDF files, because the
  model is then probably broken rather than the individual scans. The failed files themselves stay `FAILED`.

**When a `FAILED` row is retried.** A `FAILED` row is retried when the file changed, or 24 hours after the
failure, or immediately when its `error` text
- contains `ModelNotFoundException` or `ConnectException` (model service was merely unavailable), or
- shows an infrastructure problem of our own: contains `DataAccessException`, `PSQLException`, `SQLException` or
  `SocketException` (e.g. a pooled database connection that died while the laptop slept). This also applies to
  rows stored by older versions (e.g. `org.jooq.exception.DataAccessException: Error getting connection ...`); no
  data migration is needed.

**Database connection pool.** The Agroal pool validates every connection before handing it out
(`quarkus.datasource.jdbc.validate-on-borrow=true`, `SELECT 1`, 5 s timeout), validates idle connections every 30 s,
removes idle ones every minute, and retires connections after 10 minutes (`max-lifetime`) — below typical
Docker Desktop/NAT idle timeouts — and enables TCP keep-alive. Property names and defaults were checked against
the Quarkus 3.36 Agroal sources (defaults: background validation 2 min, idle removal 5 min, no max lifetime,
no foreground validation).

## Out of scope for now

HEIC support, handwriting-specific models, a second
verification pass for low-confidence pages.
