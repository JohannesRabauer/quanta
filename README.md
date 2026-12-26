<p align="center">
    <img src="./resources/logoTitle.png">
</p>

# Quanta (ai-file-search)

For a very detailed explanation about this repository, check out
the [live coding sessions on YouTube](https://www.youtube.com/playlist?list=PLiY7ZRy4r3yYG-MiSm1JrSfVf-OkUozDS).

## 🏗️ System Architecture

```mermaid
flowchart TD

    Browser[Browser]

    subgraph Backend [Backend: Quarkus + Langchain4j]
        UI[Web UI: static HTML/CSS/JS, no CDN]
        API[REST Endpoints]
        Service[Service Layer]
        Vector[Vector Store Connector]
        LLM[LLM Connector]
        
        API --> Service
        Service --> Vector
        Service --> LLM
    end

    subgraph Database [PostgreSQL + pgvector]
        PG[(Embeddings + Metadata)]
    end

    subgraph AI [AI Provider: Ollama or OpenAI]
        Model[(Chat Model)]
        Embed[(Embeddings Model)]
        Model <---> Embed
    end

    %% Connections
    Browser --> UI
    Browser --> API
    Vector --> PG
    LLM --> Model
    Service --> PG
    Service --> Model
```

## 📂 File Watch & Ingestion Workflow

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
re-extracted), and the indexing stage then purges the `file_metadata` row and its embedding in pgvector,
so search/chat results never reference stale, deleted files. A deletion guard skips all deletions if an
unusually large share of files vanished at once (e.g. an unmounted drive); see `quanta.extraction.max-deletion-ratio`.

## 🚀 Quick start

The system supports two AI providers: **Ollama** (local models, no API key needed) and **OpenAI**.
A base `docker-compose.yml` holds the shared services (db, backend); provider-specific
overrides add the rest. The web UI is served by the backend itself: open **http://localhost:8080** (change the port with `QUANTA_HTTP_PORT`).

### With Ollama (local models)

```powershell
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up
```

Starts the backend (API + web UI on http://localhost:8080), the database, and a local Ollama container with the configured models.

### With OpenAI

Make sure `OPENAI_API_KEY` is set in your shell, then:

```powershell
docker compose -f docker-compose.yml -f docker-compose.openai.yml up
```

No Ollama container is started. The backend uses `gpt-4o-mini` for chat and `text-embedding-3-small` for embeddings.

> ⚠️ Switching providers clears the vector store (different embedding dimensions). Re-ingestion happens automatically on the next startup.

If you're actively developing the backend and want to start the other services without building or running the backend container, add `--scale backend=0`:

```powershell
# Example for Ollama profile
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up --scale backend=0
```

## 🧾 Local text extraction (vision OCR)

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
| `quanta.extraction.max-image-edge` | `1600` | Downscale limit in px |
| `quanta.extraction.pdf-render-dpi` | `200` | DPI for rendering PDF pages without usable text layer |
| `quanta.extraction.pdf-min-text-chars` | `50` | Minimum chars for a page's text layer to count as usable |
| `quanta.extraction.max-file-size-mb` | `200` | Larger files are skipped |
| `quanta.extraction.vision-max-consecutive-failures` | `5` | Consecutive vision-model failures on different files after which the remaining image/PDF files are postponed to the next run (`0` = never). A single scan the model loops on is just recorded as failed (after one retry with a higher repeat penalty) |
| `quanta.extraction.vision-retry-repeat-penalty` / `vision-retry-temperature` | `1.3` / `0.3` | Ollama options of the one extra attempt for a looping page |
| `quarkus.datasource.jdbc.validate-on-borrow`, `background-validation-interval`, `idle-removal-interval`, `max-lifetime`, `enable-keep-alive` | `true`, `30S`, `1M`, `10M`, `true` | DB pool: dead connections (laptop sleep, Docker/NAT idle timeouts) are detected before use and retired early |
| `quanta.extraction.max-deletion-ratio` | `0.5` | Safety guard: if more than this share of tracked sources (and more than 10 files) vanished, or the folder is empty, the run deletes nothing and logs an ERROR. Set `1.0` temporarily to confirm a real mass deletion |
| `quarkus.langchain4j.ollama.vision.chat-model.model-name` | `qwen3-vl:4b-instruct` | Vision model (OpenAI profile: `gpt-4o-mini`) |

**Use your own folder**: set these before `docker compose up` (host paths):

```powershell
$env:QUANTA_DOCUMENTS_PATH = "D:\Scans"            # default: ./resources/demo-files
$env:QUANTA_EXTRACTED_PATH = "D:\Scans-extracted"  # default: ./resources/extracted
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up
```

**Running on your own documents (keep data safe)**: copy `.env.example` to `.env` and set the three folders (documents, extracted text, database). Use a **separate database folder per document folder** (`QUANTA_DB_PATH`); the demo setup uses `./db/data`. The documents are mounted read-only and the extracted text goes to a different folder, so originals are never touched. Stop the demo stack first (`docker compose down`; data stays in its folder), because the container names are fixed. Back the database up with `docker exec -e PGPASSWORD=not-secure db-quanta pg_dump -U quanta -d quanta -Fc -f /tmp/quanta.dump` and `docker cp db-quanta:/tmp/quanta.dump .`.

**Privacy**: with the Ollama setup everything stays on your machine. With the OpenAI setup, documents (page images and text) are sent to OpenAI.

**Speed (6 GB VRAM)**: the 6 GB GPU cannot hold the vision model together with the others, so extraction runs over all pending files first, then indexing. Expect roughly 10-30 s per page; the first run over a big archive can take days. It is resumable (committed per file) and processes the newest files first.

**Endpoints**: `POST /extraction/run` (trigger a run), `GET /extraction/status` (counts per status, current file, progress), `GET /indexing/status` (progress and last result of the indexing stage), `GET /extraction/files?status=FAILED,CONFLICT` (rows with a status, incl. error), `GET /extraction/file?path=` (one row incl. extracted text), `GET /searchFullText?q=...` (ranked Postgres full-text search). `GET /searchFiles` combines full-text and semantic hits. The **Pipeline** tab of the web UI shows all of this and has a "Run pipeline now" button.

Full details: [`docs/extraction-spec.md`](docs/extraction-spec.md).

## 🔎 Purpose

Quanta (ai-file-search) is a local-first document search and retrieval system that:

- Watches a configured folder for new/changed files.
- Computes embeddings per file (see `agent.md`) and stores vectors + metadata in PostgreSQL (with pgvector).
- Exposes a REST API (Quarkus + Langchain4j) and serves its own web UI (search, file details with extracted text, tags, pipeline status) from the same port.
- Loads nothing from the internet in the browser: no CDN, web fonts or analytics.
- Supports **Ollama** (local models, fully offline) and **OpenAI** as interchangeable AI providers.

This repository contains the full-stack pieces (backend with built-in UI, database, and an Ollama container) and example init scripts for local use.

## 📌 Current status

- Backend: Quarkus-based service with watch/ingest, vector connector, and Langchain4j integration — actively maintained.
- UI: dependency-free HTML/CSS/JS served by Quarkus (`backend/src/main/resources/META-INF/resources/`), light + dark mode, responsive. Functional spec: [`docs/frontend-functional-spec.md`](docs/frontend-functional-spec.md).
- Database: PostgreSQL with pgvector. Example data/init scripts are in `db/`.
- AI: Ollama (local container) or OpenAI — switchable via Docker Compose overlay or Quarkus profile.

Status: development — the core features (ingestion, embedding, vector storage, query) are implemented. Expect ongoing improvements and occasional breaking changes on the `main` branch.

## 📁 What you'll find in this repo

- `backend/` — Quarkus Java service incl. the web UI (`src/main/resources/META-INF/resources/`), Docker build files, Maven wrapper.
- `db/` — init SQL for PostgreSQL / pgvector (the database runs from the pinned `pgvector/pgvector` image).
- `ollama/` — Ollama data and run scripts used by the local model container.
- `resources/demo-files/` — Sample files (sci-fi / medieval) you can use to test ingestion.

## 🛠️ Local development (recommended)

The project is designed to be runnable with Docker Compose for a quick start, or you can run components locally during development.

### Backend (Quarkus) — run from your IDE

1. Build & run locally with Ollama (default):

```powershell
cd backend
./mvnw quarkus:dev
```

Or with OpenAI (make sure `OPENAI_API_KEY` is set):

```powershell
cd backend
./mvnw quarkus:dev -Dquarkus.profile=openai
```

2. When running locally you can start the rest of the stack without the backend container:

```powershell
# Ollama
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up --scale backend=0

# OpenAI (no Ollama container needed)
docker compose -f docker-compose.yml -f docker-compose.openai.yml up --scale backend=0
```

### Web UI

The UI is plain HTML/CSS/JS in `backend/src/main/resources/META-INF/resources/` (`index.html`, `app/app.css`,
`app/app.js`) — no Node.js, no build step. It is served by the backend at `http://localhost:8080/`; in
`quarkus:dev` mode, changes to these files show up on browser reload. It only talks to the backend it is served
from (same origin), so no CORS configuration is needed.

### Database

`docker compose up` starts a Postgres 17 container from the pinned `pgvector/pgvector:0.8.7-pg17-trixie` (Debian trixie, same glibc as the earlier self-built image, so existing `db/data` collations stay valid) image; the scripts in `db/init/` enable the pgvector extension on first start. Data lives in `db/data/`.

**Schema and migrations.** The schema is managed by Flyway (`backend/src/main/resources/db/migration/V*.sql`, applied at backend start). Databases that were created before Flyway (by the former Hibernate auto-update) are adopted automatically as version 1 without touching their data; empty databases get the full schema. The vector table `embedding_chunks` is created by the pgvector store because its dimension depends on the embedding provider. Data access uses [jOOQ](https://www.jooq.org/); its typed classes are generated against a real Postgres in Testcontainers (migrations applied by Flyway) and **committed** in `backend/src/main/jooq-generated/` so that the Docker build works without a Docker daemon. To change the schema: add `V<next>__description.sql`, run `./mvnw -Pjooq-regenerate generate-sources` in `backend/` (needs Docker) and commit the migration together with the regenerated sources. `./mvnw verify` regenerates into `target/jooq-check` and fails (`GeneratedJooqUpToDateIT`) if the committed sources are stale; `-Djooq.codegen.skip=true` skips generation and that check when no Docker is available. Never edit a migration that has already been applied.

## 🐳 Docker Compose notes

| Command | Provider |
|---|---|
| `docker compose -f docker-compose.yml -f docker-compose.ollama.yml up` | Ollama (local) |
| `docker compose -f docker-compose.yml -f docker-compose.openai.yml up` | OpenAI |

- Add `--build` to rebuild images after code changes.
- Add `--scale backend=0` to skip the backend container and run it locally instead.
- If you change models or Ollama settings, restart the Ollama service to pick up configuration changes.
- **Startup order:** the Ollama container becomes *healthy* only after all required models are pulled, and the backend waits for that (plus a healthy database). The first start downloads several GB, so the backend can take a while to appear; `docker compose ps` shows the state. The backend's health is `http://localhost:8080/q/health/ready`.
- **Ports are published on `127.0.0.1` only** (backend 8080, Postgres 15432, Ollama 11434). Set `QUANTA_BIND_ADDRESS=0.0.0.0` to expose them to the network — there is no authentication, so only do that on a trusted network.
- The backend container runs as a non-root user (uid 1000). On a Linux host, `QUANTA_EXTRACTED_PATH` and `QUANTA_INBOX_PATH` must be writable by uid 1000.
- Postgres no longer uses `trust` authentication. A database that was created earlier keeps the old `pg_hba.conf` inside `db/data/`; edit it there (or recreate the database) if you want password authentication for existing data.

## ⚙️ Environment variables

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
| `QUANTA_COUNTERPART_ENABLED`, `QUANTA_COUNTERPART_ME`, `QUANTA_COUNTERPART_FOLDER` | Backend, Docker Compose | Cases tab: switch it on, your names and mail addresses, optional subfolder. See [docs/counterpart.md](docs/counterpart.md) |
| `QUANTA_INBOX_PATH` | Docker Compose | Host folder for imported mail and letters added in the browser (default `./resources/inbox`). Back it up |
| `QUANTA_MAIL_HOST`, `QUANTA_MAIL_USER`, `QUANTA_MAIL_PASSWORD`, … | Backend, Docker Compose | Read-only mail import over IMAP, off until all three are set. See [docs/mail.md](docs/mail.md) |
| `QUANTA_LOG_LLM_TRAFFIC` | Docker Compose | `true` logs every LLM request/response (default `false`; vision requests contain base64 page images). Outside Docker set `quarkus.langchain4j.log-requests` / `log-responses` |

All other configuration (DB connection, Ollama URL, model names) is handled via `docker-compose.*.yml` overlays or `backend/src/main/resources/application.properties`.

## 🔍 Search & retrieval quality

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
quanta.search.min-score=0.0
```

The web UI has a **Filters** panel next to the results (file type, modified-date range, tag), so these
constraints can be applied without crafting the query URL by hand; active filters are kept in the URL.

## 💬 Ask (chat over your files)

`POST /chat` with `{"messages": [{"role": "user", "content": "..."}, ...]}` answers a question from the
indexed files and returns `{"answer", "sources": [{"name", "path"}]}`; earlier messages are passed along so
follow-up questions work. In the web UI this is the **Ask** tab: answers show the files they are based on,
and each source opens the file's details. The conversation lives only in the open browser tab. With the
Ollama setup the question and the file summaries never leave the machine.

## 💼 Cases (Counterpart)

Every organisation has a file on you; the **Cases** tab is yours on them. It sorts letters, e-mails and call notes into
cases and collects who has to do what by when, each entry with the passage that says so. Nothing counts as a deadline
until you confirm it. From there you can write a reminder that quotes their own words, log calls, subscribe to the
deadlines in your calendar, and print the whole record. A contract radar shows what your contracts cost and the last day
to cancel each of them. Off by default; setup, method and limits are in
[docs/counterpart.md](docs/counterpart.md).

It imports mail from your mailbox (read-only) and takes letters you photograph or drop on the page
([docs/mail.md](docs/mail.md)), answers questions about a case with proof, finds questions nobody answered, and shows which
organisations keep their word.

## 🚨 Troubleshooting

- Backend fails to start: check `backend/target/*` for logs, and run `./mvnw -X` to get verbose Maven output.
- Postgres connection issues: ensure the DB container is healthy and that `PGHOST`/`PGPORT` in your environment/compose match the backend config.
- Embeddings or model errors: check the Ollama container logs (`docker compose logs ollama`) and run `docker exec ollama-quanta ollama list` to verify the models are present (they are stored in `ollama/data`).
- Backend container stays in `starting`/`waiting`: it waits for a healthy Ollama, which only happens after all models are downloaded — follow `docker compose logs -f ollama`.
- Web UI shows a different app on port 8080: another program already holds that port. Set `QUANTA_HTTP_PORT` (e.g. `8090`) and open that port instead.

If you hit an issue not covered here, open an issue with the failure logs and steps to reproduce.

## Contributing

Contributions are welcome. If you plan to add features or fix bugs:

1. Open an issue to discuss the change.
2. Create a feature branch from `main`.
3. Provide tests where appropriate (backend unit/integration tests; check UI changes in the browser in light and dark mode).
4. Send a pull request referencing the issue.

## License

There is no licence file in this repository yet. Until one is added, no licence is granted; ask the project owner before reusing the code.