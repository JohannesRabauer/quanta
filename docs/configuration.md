# Configuration and operation

Setup in short: [README](../README.md). This page lists the settings and explains what happens behind them.

## Environment variables

| Variable | Used by | Description |
|---|---|---|
| `OPENAI_API_KEY` | Backend (OpenAI profile) | Your OpenAI API key |
| `QUARKUS_PROFILE` | Backend | Set to `openai` to use OpenAI; omit for Ollama (default) |
| `QUANTA_DOCUMENTS_PATH` | Docker Compose | Host folder with your documents (default `./resources/demo-files`) |
| `QUANTA_EXTRACTED_PATH` | Docker Compose | Host folder for extracted `.quanta.txt` files (default `./resources/extracted`) |
| `QUANTA_DB_PATH` | Docker Compose | Host folder with the PostgreSQL data (default `./db/data`) |
| `QUANTA_HTTP_PORT` | Docker Compose | Host port of the web UI / API (default `8080`) |
| `QUANTA_BIND_ADDRESS` | Docker Compose | Host address the ports are published on (default `127.0.0.1`) |
| `QUANTA_DB_PASSWORD` | Docker Compose | Postgres password (default `not-secure`; only relevant for a fresh `db/data`) |
| `QUANTA_EMBEDDING_MODEL`, `QUANTA_CHAT_MODEL`, `QUANTA_VISION_MODEL` | Docker Compose (Ollama) | Ollama models that get pulled and used (defaults `qwen3-embedding:0.6b`, `qwen3-vl:4b-instruct` for chat and vision). Keep the embedding model's dimension in sync with `quarkus.langchain4j.pgvector.dimension` |
| `QUANTA_COUNTERPART_ENABLED`, `QUANTA_COUNTERPART_ME`, `QUANTA_COUNTERPART_FOLDER` | Backend, Docker Compose | Cases tab: switch it on, your names and mail addresses, optional subfolder. See [counterpart.md](counterpart.md) |
| `QUANTA_INBOX_PATH` | Docker Compose | Host folder for imported mail and letters added in the browser (default `./resources/inbox`). Back it up |
| `QUANTA_MAIL_HOST`, `QUANTA_MAIL_USER`, `QUANTA_MAIL_PASSWORD`, … | Backend, Docker Compose | Read-only mail import over IMAP, off until all three are set. See [mail.md](mail.md) |
| `QUANTA_SCAN_EVERY` | Docker Compose | How often folder and mailbox are checked (default `600s`) |
| `QUANTA_PDF_PASSWORDS` | Docker Compose | Passwords tried on protected PDFs, comma separated |
| `QUANTA_EXTRACTION_CONCURRENCY` | Docker Compose (Ollama) | Files read at the same time (default `1`) |
| `QUANTA_LOG_LLM_TRAFFIC` | Docker Compose | `true` logs every LLM request/response (default `false`; vision requests contain base64 page images). Outside Docker set `quarkus.langchain4j.log-requests` / `log-responses` |

All other configuration (DB connection, Ollama URL, model names) is handled via `docker-compose.*.yml` overlays or `backend/src/main/resources/application.properties`.

## Docker Compose

| Command | Provider |
|---|---|
| `docker compose -f docker-compose.yml -f docker-compose.ollama.yml up` | Ollama (local) |
| `docker compose -f docker-compose.yml -f docker-compose.openai.yml up` | OpenAI |

- Add `--build` to rebuild images after code changes.
- Add `--scale backend=0` to skip the backend container and run it locally instead.
- If you change models or Ollama settings, restart the Ollama service to pick up configuration changes.
- Always name both files. `docker-compose.yml` alone starts the backend without a model server.
- **Startup order:** the Ollama container becomes *healthy* only after all required models are pulled, and the backend waits for that (plus a healthy database). The first start downloads several GB, so the backend can take a while to appear; `docker ps` shows the state. The backend's health is `http://localhost:8080/q/health/ready`.
- **Ports are published on `127.0.0.1` only** (backend 8080, Postgres 15432, Ollama 11434). Set `QUANTA_BIND_ADDRESS=0.0.0.0` to expose them to the network — there is no authentication, so only do that on a trusted network.
- The backend container runs as a non-root user (uid 1000). On a Linux host, `QUANTA_EXTRACTED_PATH` and `QUANTA_INBOX_PATH` must be writable by uid 1000.
- Postgres no longer uses `trust` authentication. A database that was created earlier keeps the old `pg_hba.conf` inside `db/data/`; edit it there (or recreate the database) if you want password authentication for existing data.

## Switching between Ollama and OpenAI

The two use embeddings of different size, so the vector table has to be built again. Stop the backend, drop the table
`embedding_chunks`, start with the other compose file and press **Re-index all** on the Pipeline tab (or call
`POST /indexing/run?force=true`):

```powershell
docker exec -e PGPASSWORD=not-secure db-quanta psql -U quanta -d quanta -c "DROP TABLE IF EXISTS embedding_chunks"
```

Extracted texts and everything on the Cases tab stay. Summaries and tags are written again, so **tags you corrected by hand
are replaced**.

## Backup

- **Database** (index, tags, and everything you confirmed or wrote on the Cases tab):
  `docker exec -e PGPASSWORD=not-secure db-quanta pg_dump -U quanta -d quanta -Fc -f /tmp/quanta.dump`, then
  `docker cp db-quanta:/tmp/quanta.dump .` (use your own password if you set `QUANTA_DB_PASSWORD`).
- **Inbox folder** (`QUANTA_INBOX_PATH`): imported mail and letters added in the browser may exist nowhere else.

Use a separate database folder for each documents folder, and stop one setup (`docker compose` with the same `-f` files and
`down`; the data stays) before you start another: the container names are fixed.

## Reading files (extraction)

Quanta's first pipeline stage, **extraction**, turns every supported file in the watched folder
into a Markdown text file named `<name>.<ext>.quanta.txt` (e.g. `scan.pdf` → `scan.pdf.quanta.txt`).
Scans and photos are read by a **local vision model** (Ollama, default `qwen3-vl:4b-instruct`) instead of
classic OCR; PDFs use their text layer per page when usable and fall back to the vision model
otherwise; Office/text files go through Tika. The text is also stored in Postgres for full-text search,
and the indexing stage (summary, tags, embeddings) then works on the extracted text. The `.quanta.txt`
files are useful on their own, e.g. for feeding another AI later.

**Output location**

- `MIRROR` (default): files go to a separate folder with the same structure as the originals, so the documents can be mounted read-only.
- `SIDECAR`: files are written next to the originals (the documents mount must then not be `:ro`).

**File format**: a front matter block (`quanta-source`, `quanta-source-sha256`, `quanta-method`, `quanta-model`, `quanta-extracted-at`), then the Markdown body with `<!-- page N -->` markers for multi-page sources. Text stays in the document's language.

**Manual edits are preserved**: if you edit a `.quanta.txt` by hand, Quanta never overwrites it; your edited text is used for search and indexing. If the source file changes as well, the entry is flagged `CONFLICT` and logged. Quanta only deletes or overwrites `.quanta.txt` files that carry its front matter, and never touches originals. Deleted or moved sources are cleaned up/moved along (no re-extraction for renames).

**Configuration** (env var form in Docker: `QUANTA_EXTRACTION_OUTPUT_MODE`, …)

| Property | Default | Meaning |
|---|---|---|
| `quanta.extraction.enabled` | `true` | Run the extraction stage |
| `quanta.indexing.enabled` | `true` | Run the indexing stage |
| `quanta.extraction.output-mode` | `MIRROR` | `MIRROR` or `SIDECAR` |
| `quanta.extraction.mirror-path` | required in MIRROR | Mirror root, must not be inside the watched folder |
| `quanta.scan.every` | `600s` | How often the watched folder is scanned (env `QUANTA_SCAN_EVERY`); a run that is still busy is not started twice |
| `quanta.extraction.max-image-edge` | `1280` | Downscale limit in px |
| `quanta.extraction.pdf-render-dpi` | `150` | DPI for rendering PDF pages without usable text layer |
| `quanta.extraction.concurrency` | `2` (Docker with Ollama: `1`) | Files read at the same time (env `QUANTA_EXTRACTION_CONCURRENCY`). Keep it equal to `OLLAMA_NUM_PARALLEL` |
| `quanta.extraction.pdf-min-text-chars` | `50` | Minimum chars for a page's text layer to count as usable |
| `quanta.extraction.max-file-size-mb` | `200` | Larger files are skipped |
| `quanta.extraction.vision-max-consecutive-failures` | `5` | Consecutive vision-model failures on different files after which the remaining image/PDF files are postponed to the next run (`0` = never). A single scan the model loops on is just recorded as failed (after one retry with a higher repeat penalty) |
| `quanta.extraction.vision-retry-repeat-penalty` / `vision-retry-temperature` | `1.3` / `0.3` | Ollama options of the one extra attempt for a looping page |
| `quarkus.datasource.jdbc.validate-on-borrow`, `background-validation-interval`, `idle-removal-interval`, `max-lifetime`, `enable-keep-alive` | `true`, `30S`, `1M`, `10M`, `true` | DB pool: dead connections (laptop sleep, Docker/NAT idle timeouts) are detected before use and retired early |
| `quanta.extraction.max-deletion-ratio` | `0.5` | Safety guard: if more than this share of tracked sources (and more than 10 files) vanished, or the folder is empty, the run deletes nothing and logs an ERROR. Set `1.0` temporarily to confirm a real mass deletion |
| `quarkus.langchain4j.ollama.vision.chat-model.model-name` | `qwen3-vl:4b-instruct` | Vision model (OpenAI profile: `gpt-4o-mini`) |

**Privacy**: with the Ollama setup everything stays on your machine. With the OpenAI setup, documents (page images and text) are sent to OpenAI.

**Speed (6 GB VRAM)**: the 6 GB GPU cannot hold the vision model together with the others, so extraction runs over all pending files first, then indexing. Expect roughly 10-30 s per page; the first run over a big archive can take days. It is resumable (committed per file) and processes the newest files first.

**Endpoints**: `POST /extraction/run` (trigger a run), `GET /extraction/status` (counts per status, current file, progress), `GET /indexing/status` (progress and last result of the indexing stage), `GET /extraction/files?status=FAILED,CONFLICT` (rows with a status, incl. error), `GET /extraction/file?path=` (one row incl. extracted text), `POST /extraction/unlock` (read one password-protected PDF; the password is not stored), `GET /searchFullText?q=...` (ranked Postgres full-text search). `GET /searchFiles` combines full-text and semantic hits. The **Pipeline** tab of the web UI shows all of this and has a "Run pipeline now" button.

Full details: [extraction-spec.md](extraction-spec.md).

### What happens in a run

```mermaid
flowchart TD

    subgraph Watcher [Folder Watcher]
        FW[Monitor target folder for files]
        Hash[Compute file hash]
        Diff[Diff scanned paths vs stored metadata]
    end

    subgraph Extract [Stage 1: Extraction]
        Route{File type?}
        Vision[Vision model: images + scanned PDF pages]
        Tika[Tika / PDF text layer: office, text, PDFs with text]
        Out[Write .quanta.txt]
    end

    subgraph DB [PostgreSQL + pgvector]
        Ext[(Extracted text + full-text index)]
        Meta[(Stored Hashes + Metadata)]
        Vectors[(Embeddings Storage)]
    end

    subgraph AI [Ollama Container]
        VisionModel[(Vision Model)]
        EmbedModel[(Embeddings + Chat Model)]
    end

    FW --> Hash
    Hash -->|New or changed| Route
    Route --> Vision
    Route --> Tika
    Vision <--> VisionModel
    Vision --> Out
    Tika --> Out
    Out --> Ext

    Ext -->|Stage 2: Indexing| Chunk[Summary, tags, chunks]
    Chunk --> EmbedModel
    EmbedModel --> Vectors
    Meta <-- Store hash + metadata --- Vectors

    Hash -->|Hash exists & unchanged| Skip[Skip processing]

    FW --> Diff
    Diff -->|Source missing on disk| Purge[Delete .quanta.txt, extraction row, metadata row + embedding]
    Purge --> Ext
    Purge --> Meta
    Purge --> Vectors
```

Every scheduled run also detects **deleted files**: the extraction stage removes the `.quanta.txt`
and extraction row of every source that no longer exists on disk (moved files are re-keyed, not
re-extracted), and the indexing stage then purges the `file_metadata` row and its embeddings in pgvector,
so search/chat results never reference stale, deleted files. A deletion guard skips all deletions if an
unusually large share of files vanished at once (e.g. an unmounted drive); see `quanta.extraction.max-deletion-ratio`.

With Cases switched on, a third stage follows after indexing: see [counterpart.md](counterpart.md#how-it-works).

## Search

`GET /searchFiles` is a hybrid search in two tiers, de-duplicated by path:

1. **Exact text hits** — Postgres full-text search (German + English) over the *extracted text of the whole
   document* (`extraction` table). These come first, so exact terms like invoice numbers or names always
   rank at the top.
2. **Fused hits** — two signals merged with Reciprocal Rank Fusion, so a file that ranks highly on either
   signal still surfaces, and files that rank well on both are boosted above single-signal matches:
   - **Vector search** — semantic similarity from the embedding model against `PgVectorEmbeddingStore`.
   - **Keyword search** — Postgres full-text search (`to_tsvector`/`ts_rank`) over each file's summary, tags, and path.

`GET /searchFullText?q=` returns only tier 1 (the UI's *Exact* mode) and accepts the same filters
(`extension`, `modifiedAfter`, `modifiedBefore`, `tag`); filters apply to both tiers.

Query parameters on `/searchFiles`:

| Param | Type | Description |
|---|---|---|
| `prompt` | string (required) | The search query |
| `extension` | string | Restrict results to a file extension (e.g. `pdf`, `.pdf`) |
| `modifiedAfter` | epoch millis | Only include files modified at or after this time |
| `modifiedBefore` | epoch millis | Only include files modified at or before this time |
| `tag` | string | Restrict results to files carrying this tag |
| `topK` | int | Override the number of fused (tier 2) results (defaults to `quanta.search.default-top-k`) |

Retrieval defaults are configurable in `application.properties`:

```properties
quanta.search.default-top-k=10
quanta.search.min-score=0.66
```

`min-score` is calibrated for `qwen3-embedding:0.6b`; adjust it when you change the embedding model.

The web UI has a **Filters** panel next to the results (file type, modified-date range, tag), so these
constraints can be applied without writing the URL by hand; active filters are kept in the URL.

## Ask

`POST /chat` with `{"messages": [{"role": "user", "content": "..."}, ...]}` answers a question from the
indexed files and returns `{"answer", "sources": [{"name", "path", "page"}]}`; earlier messages are passed along so
follow-up questions work. In the web UI this is the **Ask** tab: answers show the files they are based on,
and each source opens the file's details. The conversation lives only in the open browser tab. With the
Ollama setup the question and the passages used never leave the machine.
