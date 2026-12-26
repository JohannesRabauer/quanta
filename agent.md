# Quanta (AI File Search) - Agent Documentation

> **Purpose**: This document provides a comprehensive overview of the Quanta project for AI agents/assistants to quickly understand the codebase, architecture, and development workflows.

---

## 📋 Project Overview

**Quanta** is a local-first AI-powered document search and retrieval system that uses vector embeddings and semantic search to find files based on natural language queries.

### Key Features
- **File Watching**: Automatically monitors a configured folder for new/changed files
- **Two-stage pipeline (extract → index)**: Stage 1 *extraction* turns every file into `<name>.<ext>.quanta.txt` (Markdown; images/scanned PDFs via a local Ollama vision model `qwen3-vl:4b-instruct`, PDF text layer, Tika for office/text) and stores the text in the `extraction` table. Stage 2 *indexing* creates summary, tags and embeddings from the extracted text. Spec: [`docs/extraction-spec.md`](docs/extraction-spec.md) (read it before touching this code).
- **Smart Ingestion**: Chunks documents, computes embeddings, stores vectors + metadata
- **Semantic Search**: Natural language search powered by local LLM (Ollama)
- **Cases (Counterpart), optional**: sorts letters and mail into cases, collects who owes what by when, finds contracts and their last day to cancel. The model only proposes; code proves every value against the text; nothing counts until the user confirms it. Off by default. Guide: [`docs/counterpart.md`](docs/counterpart.md) (read it before touching this code)
- **Inbox**: read-only IMAP import and letters added in the browser, stored outside the documents folder. Guide: [`docs/mail.md`](docs/mail.md)
- **Local-First**: No cloud dependencies - runs entirely on local infrastructure
- **Built-in web UI**: dependency-free HTML/CSS/JS served by Quarkus itself (search, details with extracted text, tags, pipeline status); no CDN assets. Spec: [`docs/frontend-functional-spec.md`](docs/frontend-functional-spec.md)

### Technology Stack
- **UI**: static `index.html` + vanilla ES module + plain CSS in `backend/src/main/resources/META-INF/resources/` (no framework, no build step)
- **Backend**: Quarkus 3.36, Java 21, quarkus-langchain4j 1.10
- **Database**: PostgreSQL with pgvector extension
- **AI/ML**: Ollama (local LLM), embedding models
- **Build Tools**: Maven
- **Deployment**: Docker Compose

---

## 🏗️ Architecture

```
┌─────────────────────────────────────────────────────────────┐
│            Browser: web UI served by the backend            │
│  - Search, results + detail panel, extracted text           │
│  - Tags overview + editing, pipeline status / run trigger   │
│  - Ask (chat), Cases (deadlines, contracts, letters)        │
└────────────────┬────────────────────────────────────────────┘
                 │ same origin: static files + REST API
┌────────────────▼────────────────────────────────────────────┐
│                  Backend (Quarkus + Langchain4j)            │
│  - Web UI (META-INF/resources)                              │
│  - FilesResource, ExtractionResource (REST endpoints)       │
│  - FileWatcherService (monitors folder)                     │
│  - Extraction stage (vision OCR -> .quanta.txt + DB text)   │
│  - IndexingService (summary, tags, chunked embeddings)      │
│  - DocumentAnalysisService (LLM: summary/tags/relations)    │
│  - EmbeddingService (chunk index in pgvector)               │
│  - RetrievalService (hybrid search), ChatService (RAG chat) │
│  - CounterpartService (cases, deadlines, contracts)         │
│  - MailImportService + Inbox (IMAP import, added letters)   │
└────────────┬──────────────────────┬─────────────────────────┘
             │                      │
┌────────────▼──────────┐  ┌────────▼────────────┐
│  PostgreSQL + pgvector│  │  Ollama Container   │
│  - File metadata      │  │  - LLM models       │
│  - Vector embeddings  │  │  - Embedding models │
│  - Hashes (dedup)     │  │                     │
│  - Cases + contracts  │  │                     │
└───────────────────────┘  └─────────────────────┘
```

---

## 📁 Directory Structure

```
ai-file-search/
├── backend/                    # Quarkus Java backend
│   ├── src/main/java/dev/rabauer/quanta/backend/
│   │   ├── resources/         # REST endpoints
│   │   │   ├── FilesResource.java
│   │   │   ├── FileMetadataDto.java
│   │   │   └── TagCount.java
│   │   ├── services/          # Business logic
│   │   │   ├── FileWatcherService.java
│   │   │   ├── EmbeddingService.java   # chunk index (embedding_chunks)
│   │   │   ├── Chunker.java            # text -> overlapping chunks with page numbers
│   │   │   ├── IndexingService.java
│   │   │   ├── DocumentAnalysisService.java  # structured output: summary, tags, relations
│   │   │   ├── ChatService.java
│   │   │   ├── RetrievalService.java
│   │   │   └── TextExtractorService.java
│   │   ├── storage/           # Data access (jOOQ): FileMetadata(+Repository), FullTextSearchRepository
│   │   ├── extraction/        # Extraction stage + ExtractionResource
│   │   ├── inbox/             # Inbox folder, IMAP import, InboxResource
│   │   └── counterpart/       # Cases tab
│   │       ├── CounterpartService.java    # third stage: sort, find deadlines and contracts, check
│   │       ├── CounterpartAnalyst.java    # prompts: case, obligations, judge, compare
│   │       ├── ContractAnalyst.java       # prompts: terms of a contract, whose contract it is
│   │       ├── ContractFinder.java        # keeps only values proven by a sentence (Clauses, Durations)
│   │       ├── ContractTerms.java         # last day to cancel, plain date arithmetic
│   │       ├── CaseInsightService.java    # ask about a case, find gaps (prompts: CaseAssistant)
│   │       └── CounterpartResource.java, ContractResource.java
│   ├── src/main/resources/
│   │   ├── application.properties
│   │   ├── db/migration/      # Flyway migrations (V1 baseline, ...) - also the input of the jOOQ codegen
│   │   └── META-INF/resources/ # Web UI (served at /)
│   │       ├── index.html     # Shell, icon sprite, theme bootstrap
│   │       └── app/           # ES modules (app, counterpart, contracts, letter, insights), app.css
│   ├── pom.xml               # Maven dependencies
│   └── Dockerfile.with-build
│
├── db/                        # Database setup
│   └── init/                 # SQL initialization scripts
│
├── ollama/                    # Ollama configuration
│   ├── data/                 # Model data (gitignored)
│   └── init/
│       └── run_ollama.sh     # Startup script
│
├── resources/
│   └── demo-files/           # Sample files for testing
│
├── docs/                     # Guides and specs; start with README.md
├── experiments/              # Measurements on invented documents
├── docker-compose.yml        # Database + backend; always add one of the next two
├── docker-compose.ollama.yml # Local models
├── docker-compose.openai.yml # OpenAI
├── README.md                 # Project documentation
└── agent.md                  # This file
```

---

## 🧾 Extraction Stage (summary)

Full spec: `docs/extraction-spec.md`. Key points:
- Pipeline `extract → index → cases` (the last one: `quanta.counterpart.enabled`); the first two toggled by `quanta.extraction.enabled` / `quanta.indexing.enabled`. The vision model does not fit the 6 GB GPU together with the chat/embedding models, so extraction runs over all pending files (newest first, resumable per file), then indexing.
- Output `MIRROR` (default, `quanta.extraction.mirror-path`, documents mount read-only) or `SIDECAR` (next to originals, needs rw mount). Docker host paths: `QUANTA_DOCUMENTS_PATH`, `QUANTA_EXTRACTED_PATH`.
- `.quanta.txt` has front matter (`quanta-source`, `quanta-source-sha256`, ...) and `<!-- page N -->` markers. Never overwrite/delete a `.quanta.txt` without Quanta front matter; manually edited files (hash differs from `written_sha256`) are never overwritten and their text is used for DB/indexing; source + manual edit changed → status `CONFLICT`.
- Table `extraction` (PK `source_path`; `content_sha256`, `output_path`, `method`, `model`, `status`, `text`, `written_sha256`, ...) with a German+English GIN full-text index; `file_metadata.content_sha256` links indexing to hashes.
- Named langchain4j model `vision` (Ollama `qwen3-vl:4b-instruct`, OpenAI `gpt-4o-mini`); Ollama runs with `OLLAMA_MAX_LOADED_MODELS=2` (chat + embedding alternate during indexing; Ollama evicts by VRAM), no preloading; vision model gets `num-ctx=8192`, `num-predict=4096`.
- Endpoints: `POST /extraction/run`, `GET /extraction/status`, `GET /searchFullText?q=`; `GET /searchFiles` is hybrid (exact full-text first, then RRF of vector + metadata keywords).

---

## 🔌 API Endpoints

Base URL: `http://localhost:8080` (Docker; the web UI is served from the same origin at `/`).
OpenAPI: `/q/openapi`, Swagger UI in dev mode: `/q/swagger-ui`.

| Method & path | Purpose |
|---|---|
| `GET /searchFiles?prompt=` | Hybrid search, at most `topK` (default 10) files: exact full-text hits on the extracted text first (excerpt with `<mark>` highlights), then vector hits (best chunk per file, similarity ≥ `quanta.search.min-score`) + summary/tags/path keyword hits fused with Reciprocal Rank Fusion → `FileMetadataDto[]` (`name`, `path`, `lastModified` epoch ms, `summary`, `tags`, `relations`; tags/relations comma-separated; plus `snippet`, `page`, `score` of the best matching passage, each null if unknown). Optional `extension`, `modifiedAfter`, `modifiedBefore` (epoch ms), `tag`, `topK`; filters narrow the vector candidates inside the query (path restriction) |
| `GET /searchFullText?q=` | Ranked Postgres full-text search only (German + English); same filter params |
| `POST /chat` | `{messages: [{role, content}]}` → `{answer, sources: [{name, path, page}]}`; hybrid retrieval (vector chunks + full-text hits), the top chunks (text, file, page) go into the system prompt within `quanta.chat.context-chars`, only the last `quanta.chat.max-history-messages` messages are sent; `sources` are only the files whose chunks were used |
| `GET /searchByTag?tag=` | Files carrying the tag (case-insensitive) |
| `GET /tags` | All tags with file counts `[{tag, count}]`, most used first |
| `GET /files/metadata?path=` | One `FileMetadataDto` (also for extracted-but-not-indexed files); 404 if unknown |
| `GET /files/original?path=` | The original file (only paths known to Quanta); PDFs/images/text inline, HTML/SVG/XML as plain text, others as download, sandbox CSP |
| `POST /updateTags?path=` | Body `text/plain` comma-separated tags; 404 if the file has no metadata row yet |
| `POST /extraction/run` | Start an extraction run: 202, or 409 with a plain-text reason (already running / disabled) |
| `GET /extraction/status` | `{enabled, running, currentFile, done, total, startedAt, counts{DONE,FAILED,UNSUPPORTED,SKIPPED,CONFLICT}}` |
| `POST /indexing/run?force=false` | Starts an indexing run in the background (202; 409 if one is running or indexing is disabled). `force=true` indexes every file again (after changing models or prompts) |
| `GET /indexing/status` | `{enabled, running, currentFile, done, total, startedAt, finishedAt, lastResult}` of the indexing stage, which runs after every extraction run |
| `GET /extraction/files?status=FAILED,CONFLICT&limit=200` | Extraction rows with these statuses (no text), newest first |
| `GET /extraction/file?path=` | One extraction row incl. `text`, `method`, `model`, `pageCount`, `outputPath`, `error`; 404 if unknown |
| `POST /extraction/unlock` | `{path, password}`: reads one password-protected PDF; 422 if the password is wrong; it is not stored |
| `GET /inbox/status`, `POST /inbox/mail` | Uploads and mail import: state; fetch mail now |
| `PUT /inbox/files?name=` | Body `application/octet-stream`: add a letter (at most 50 MB) |
| `GET /counterpart/status`, `POST /counterpart/run` | Cases: state of the analysis; start it |
| `GET /counterpart/overview`, `/history`, `/cases/{id}`, `/source?path=` | Data of the Cases tab; `source` is the text of a document with its proven passages |
| `POST /counterpart/cases/{id}/ask`, `/check` | Answer a question from one case with quotes; find unanswered questions and contradictions |
| `PUT /counterpart/cases/{id}`, `POST .../merge`, `.../notes`, `.../obligations` | Edit or join cases, add notes and deadlines |
| `PUT /counterpart/obligations/{id}`, `DELETE /counterpart/obligations/{id}`, `/notes/{id}` | Confirm, change or delete |
| `PUT /counterpart/documents/case?path=`, `/documents/author?path=` | Correct the case or the writer of a document |
| `GET /counterpart/cases/{id}/bundle.zip`, `/counterpart/calendar.ics` | All originals of a case; calendar feed |
| `GET, POST /counterpart/contracts`, `PUT, DELETE /counterpart/contracts/{id}` | Contracts with the calculated last day to cancel (`?today=` sets the reference day); periods are ISO 8601 (`P3M`) |

---

## 🚀 Development Workflows

### Starting the Full Stack

```bash
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up --build

# Services:
# - Web UI + API: http://localhost:8080
# - Database: localhost:15432
# - Ollama: localhost:11434
```

### Local Development (Recommended)

```bash
# Start database and Ollama (skip the backend container)
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up --scale backend=0

# In a separate terminal, run the backend locally (serves the UI too)
cd backend
./mvnw quarkus:dev
# http://localhost:8080 — Java and UI file changes apply on reload
```

The UI lives in `backend/src/main/resources/META-INF/resources/`. There is no Node.js toolchain: edit
`app/app.js` / `app/app.css` and reload. Keep it dependency-free and offline (no CDN, no web fonts);
insert dynamic content only as text nodes (the `h()` helper), never via `innerHTML`.

### Building for Production

```bash
cd backend
./mvnw clean package
```

### Running Tests

```bash
cd backend
./mvnw test     # unit tests
./mvnw verify   # plus integration tests and the jOOQ check (needs Docker)
```

Do not run `verify` while the Ollama container is busy on a machine with little memory. How well the model recognises
things is measured separately: `experiments/counterpart` and `experiments/contracts`. Use invented documents only; the
repository is public.

---

## 🔧 Configuration

### Backend Configuration
File: `backend/src/main/resources/application.properties`

Key settings:
- Database connection (JDBC URL, credentials)
- Ollama base URL
- File watch directory path
- Logging levels
- Models: chat + indexing `qwen3-vl:4b-instruct` (`num-ctx=8192`; the named model `indexing` runs at temperature 0), embeddings `qwen3-embedding:0.6b`
- `quanta.search.min-score` (0.66, calibrated for qwen3-embedding:0.6b on the demo files), `quanta.search.default-top-k`
- `quanta.indexing.chunk-chars` / `chunk-overlap-chars` / `analysis-max-chars`; `quanta.chat.max-chunks` / `context-chars` / `max-history-messages`
- `quanta.embedding.query-instruction-enabled` (qwen3-embedding wants `Instruct: ...\nQuery: ` before queries; off for OpenAI)

### UI Configuration
None. The UI calls the API on the same origin with relative URLs, so no API base URL and no CORS settings are needed.

### Docker Compose Environment Variables
File: `docker-compose.yml`

Services configured:
- **ollama**: GPU support, model persistence
- **db**: PostgreSQL with pgvector, custom port 15432
- **backend**: Connected to db and Ollama
- The backend serves the web UI on port 8080

---

## 🗄️ Database Schema

### Table: `extraction`
One row per source file (extraction stage); see the Extraction Stage section and `docs/extraction-spec.md`. Statuses: `DONE`, `FAILED`, `UNSUPPORTED`, `SKIPPED`, `CONFLICT`.

### Table: `file_metadata`
Stores file information (summary, tags, relations, hashes, `index_version`). Embeddings are not stored here but in table `embedding_chunks` (below).

**Columns**: `path` (PK), `last_modified`, `content_sha256`, `indexed_text_sha256`, `index_version`, `summary`, `tags` (comma-separated), `relations`. The authoritative definition is `backend/src/main/resources/db/migration/`.

### Tables: `counterpart_*`
`counterpart_case`, `counterpart_document`, `counterpart_obligation`, `counterpart_note`, `counterpart_contract` (V3 to V6). Rows the user confirmed or changed are never overwritten by a later run. Raise `CounterpartService.ANALYSIS_VERSION` when prompts or rules change: every document is then analysed again once.

### Data layer: Flyway + jOOQ
- **Schema = Flyway migrations** in `backend/src/main/resources/db/migration/` (`V<n>__description.sql`, run at startup). There is no Hibernate/Panache any more; Hibernate-style auto-DDL does not exist.
- **Databases created before Flyway** (by Hibernate `update`) are adopted with `quarkus.flyway.baseline-on-migrate=true` + `baseline-version=1`: V1 is skipped for them, V2 (idempotent `ADD COLUMN IF NOT EXISTS`/`CREATE INDEX IF NOT EXISTS`) catches up very old installs. Empty databases run V1, V2, ... The baseline only happens for a non-empty schema without `flyway_schema_history`, so the pgvector extension (objects owned by the extension) does not count as content. A legacy column `file_metadata.vector_uuid` may still exist in old databases; it is not used and not in V1.
- **jOOQ code generation** (`testcontainers-jooq-codegen-maven-plugin` 0.0.4): starts a real `pgvector/pgvector:0.8.7-pg17-trixie` container (Testcontainers), applies `db/migration/*.sql` with Flyway (the plugin needs Flyway 9.x, set via `flyway.codegen.version`; the app itself uses Quarkus' Flyway) and generates typed classes from the live catalog into package `dev.rabauer.quanta.backend.jooq`. `embedding_chunks` (pgvector column, owned by the store) and `flyway_schema_history` are excluded. Forced types: `extraction.status` -> `ExtractionStatus` (enum converter), `timestamptz` -> `Instant`.
- **The generated sources are committed** in `backend/src/main/jooq-generated/` (added as a source root by `build-helper-maven-plugin`) because `backend/Dockerfile.with-build` has no Docker daemon and cannot run Testcontainers. The Docker build only runs `package -DskipTests`, which never reaches the codegen, so it needs no flag.
- **Staleness check**: in the default build the plugin execution `jooq-check` (phase `pre-integration-test`) regenerates into `target/jooq-check` and `GeneratedJooqUpToDateIT` fails if that differs from the committed sources (so `./mvnw verify` on a machine with Docker always proves they match the migrations). `-Djooq.codegen.skip=true` skips both generation and the check (use it without Docker). `quarkus:dev` does not trigger codegen.
- **Runtime**: `io.quarkiverse.jooq:quarkus-jooq` (2.2.0) provides the `DSLContext` (dialect `POSTGRES`) on the Agroal datasource, so jOOQ queries join Narayana transactions (`@Transactional`, `QuarkusTransaction`). `Extraction` and `FileMetadata` are plain detached value classes; repositories (`ExtractionRepository`, `FileMetadataRepository`, `FullTextSearchRepository`) map them from/to the generated records. Full-text SQL (`to_tsvector`, `ts_rank`, `ts_headline`) is written as plain-SQL fields; the tsvector expression must stay identical to the `extraction_text_fts` index in V1.
- **Adding a migration**: create `V<next>__what.sql` in `db/migration` (never edit an applied one), then run `./mvnw -Pjooq-regenerate generate-sources` in `backend/` (needs Docker; overwrites `src/main/jooq-generated`) and commit the migration together with the regenerated sources. Use the new columns through `Tables.*`. If you forget, `./mvnw verify` fails in `GeneratedJooqUpToDateIT` with that command as hint. Postgres-only DDL needs no special markers any more (a real Postgres runs the scripts). Repository SQL is tested in `RepositoriesIT` (Testcontainers Postgres migrated by Flyway).
- **jOOQ conventions**: inject `DSLContext` (never `DSL.using`), transactions via `@Transactional`/`QuarkusTransaction`; select explicit columns (never the large `extraction.text` in list queries); upserts with `onConflict(...).doUpdate()`; map rows with `Records.mapping(Record::new)` into small records inside the repository; plain SQL only for Postgres full-text and only in `storage/PgTextSearch` (bind variables, never string concatenation); settings (no schema rendering, unquoted lower-case names) in `storage/JooqSettings`, wired by `quarkus.jooq.configuration`.
- **`embedding_chunks` is not migrated**: its vector dimension depends on the provider (1024 Ollama, 1536 OpenAI; `quarkus.langchain4j.pgvector.dimension`), so the pgvector store creates it itself (`create-table` default true). Trade-off: a migration with a placeholder would make the schema explicit but the dimension would be frozen at first install and switching providers would need a new migration + re-embedding anyway; leaving it to the store keeps one source of truth for the dimension. Switching provider/dimension requires dropping `embedding_chunks` and re-index all files.

---

## 🎨 Web UI Architecture

Full functional spec and design decisions: [`docs/frontend-functional-spec.md`](docs/frontend-functional-spec.md).

- `index.html`: header (search field with All/Exact mode, pipeline status pill, theme toggle), tabs
  (Search / Ask / Cases / Tags / Pipeline), an inline SVG icon sprite, and a tiny inline script that applies the stored theme
  before first paint.
- `app/counterpart.js` (Cases tab), `contracts.js` (contracts page), `letter.js` (letter templates), `insights.js` (track records, silent cases).
- `app/app.js`: entry module. State lives in a plain `state` object and the URL (`?q=&mode=exact`, `?tag=`,
  `?view=ask|cases|tags|pipeline`, filters `&ext=&from=&to=&ftag=`, `&file=` for the selected file); `render()` derives the DOM from it. Stale search
  responses are ignored via a sequence number. Pipeline status is polled every 3 s while running, 30 s otherwise,
  paused while the tab is hidden.
- `app/app.css`: semantic colour tokens on `:root`, dark values under `prefers-color-scheme: dark` (unless
  `data-theme="light"`) and `[data-theme="dark"]`; flat style, teal primary, system font stack; the detail panel
  is a sticky side pane at >= 960 px and a full-screen sheet below.
- Accessibility: skip link, landmarks, `aria-live` result count and toasts, visible focus, keyboard shortcuts
  (`/` or `Ctrl+K` focuses search, Up/Down in results, Enter/Esc in the tag editor, Esc closes the mobile sheet),
  `prefers-reduced-motion` respected.

---

## 📝 Common Development Tasks

### Adding a New File Format
1. Update the extraction stage (`TextExtractorService.java` / extraction services) to handle the new format and update the type table in `docs/extraction-spec.md`
2. Add Apache Tika dependency if needed (already included)
3. Test with sample file in `resources/demo-files/`

### Table: `embedding_chunks`
pgvector store of `EmbeddingService`: one row per chunk (~3,000 chars with 300 overlap) with `embedding`, `text` (chunk text) and JSON `metadata` `{path, chunk, page}` (`page` only for paged documents, taken from the `<!-- page N -->` markers). All chunks of a file are replaced with a metadata-filter delete on `path` when it is re-indexed, renamed or deleted. The old one-vector-per-file table `embeddings` is dropped at startup.

### Modifying Search Algorithm
1. Edit `RetrievalService.java` (fusion, tiers) or `EmbeddingService.java` (chunk search)
2. Re-calibrate `quanta.search.min-score` when changing the embedding model: query some relevant and some unrelated phrases (e.g. "banana smoothie recipe") against `/searchFiles` and pick a value between the highest unrelated and the lowest relevant `score`
3. Changing prompts, chunking or models: bump `IndexingService.INDEX_VERSION` (re-indexes automatically) or call `POST /indexing/run?force=true`

### Adding New UI Functionality
1. Add the function to `docs/frontend-functional-spec.md`
2. Add a render function in `backend/src/main/resources/META-INF/resources/app/app.js` (build DOM with `h()`)
3. Style it in `app/app.css` with the existing tokens only; check light and dark mode, 375 px width, keyboard use

### Changing AI Models
1. Update Ollama model in `ollama/init/run_ollama.sh`
2. Modify model references in `application.properties`
3. Restart the Ollama container: `docker restart ollama-quanta`

---

## 🐛 Troubleshooting

### Backend won't start
- Check database is running: `docker ps | grep db-quanta`
- Verify Ollama is accessible: `curl http://localhost:11434`
- Check logs: `docker logs backend-quanta`

### UI shows "Server not reachable"
- Verify the backend is running on port 8080 (the UI is served by it; an open tab may outlive the server)
- Inspect the browser console / network tab for failing API calls

### Database connection issues
- Ensure port 15432 is not in use
- Check credentials match in docker-compose.yml
- Verify pgvector extension is loaded: `docker exec -it db-quanta psql -U quanta -c "SELECT * FROM pg_extension;"`

### Ollama model errors
- Check available models: `docker exec ollama-quanta ollama list`
- Pull required model: `docker exec ollama-quanta ollama pull qwen3-vl:4b-instruct`
- Review Ollama logs: `docker logs ollama-quanta`

---

## 🔐 Security Notes

- Default database password is `not-secure` - **CHANGE FOR PRODUCTION**
- No CORS headers are sent: the UI is same-origin, so other websites cannot read the API from a browser
- No authentication/authorization implemented yet
- File paths are exposed in API responses
- Consider adding rate limiting for production use

---

## 📚 Key Dependencies

### Backend
- **Quarkus**: Modern Java framework
- **Langchain4j**: LLM integration framework
- **pgvector**: PostgreSQL vector similarity search
- **Apache Tika**: Document text extraction
- **jOOQ** (quarkus-jooq) + **Flyway**: Database access and schema migrations

### UI
- None: plain HTML, CSS and JavaScript served by Quarkus

---

## 🎯 Current Development Status

### ✅ Implemented Features
- File watching and automatic ingestion
- Vector embedding generation
- Semantic search via natural language
- Tag extraction and management
- Summary generation
- Related topics/entities extraction
- Built-in web UI: hybrid search, details with extracted text and original file, tag overview/editing, pipeline status and run trigger, light/dark mode
- Docker-based deployment
- Cases: deadlines, contracts, letters, questions with proof, calendar, printable record (tested with invented documents only)
- Mail import over IMAP (read-only) and adding letters in the browser

### 🚧 Known Limitations
- No user authentication
- Single-user system
- Mail import: one mailbox, no OAuth sign-in (Microsoft 365, Outlook.com)
- Cases: the model misses things and gets some wrong; see the limits in `docs/counterpart.md`
- No search history
- No pagination for large result sets

### 💡 Potential Improvements
- Implement user authentication
- Pagination for search results
- Export search results
- Advanced query syntax

---

## 🔗 Useful Commands

```bash
# View running containers
docker ps

# View specific service logs
docker logs backend-quanta -f

# Restart a service
docker restart backend-quanta

# Rebuild and restart
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up -d --build

# Access database
docker exec -it db-quanta psql -U quanta -d quanta

# Check Ollama models
docker exec ollama-quanta ollama list

# Stop everything (the data stays in its folders)
docker compose -f docker-compose.yml -f docker-compose.ollama.yml down
```

---

## 📞 Getting Help

1. Check the main [README.md](README.md) for setup instructions
2. Review [YouTube live coding sessions](https://www.youtube.com/playlist?list=PLiY7ZRy4r3yYG-MiSm1JrSfVf-OkUozDS)
3. Check container logs for error messages
4. Open an issue on the repository with logs and reproduction steps

---

## 📜 License

PolyForm Noncommercial 1.0.0, see [LICENSE.md](LICENSE.md).

---

**Last Updated**: December 26, 2026  
**Version**: 1.0.0-SNAPSHOT  
**Maintainer**: AI File Search Team
