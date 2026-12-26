# Quanta UI — functional specification

Status: implemented. Written 2026-11-30, Cases added 2026-12-26.

The earlier Next.js `frontend/` module was replaced by a UI served directly by the Quarkus backend.
This document lists everything the UI must do from a user's point of view, then the
technical decisions. Items marked **NEW** did not exist in the old Next.js UI; items marked
**API NEW** needed a new (read-only) backend endpoint.

Quanta is a private, local-first search over personal documents (mostly German, some English):
scans, photos, PDFs, office files. The UI must therefore never load anything from the
internet — no CDN scripts, no web fonts, no analytics.

## 1. Search

| # | Function | Notes | Status |
|---|---|---|---|
| S1 | One search field, focused on page load | Placeholder hints at both exact terms (invoice numbers, names) and natural-language questions | old |
| S2 | Hybrid search via `GET /searchFiles?prompt=` | Full-text hits (Postgres, German + English) first, then semantic hits (best passage per file, minimum similarity `quanta.search.min-score`); at most `topK` results, unrelated queries return nothing | old (hybrid backend is new) |
| S3 | Submit with Enter or the search button; button disabled while the field is empty | | old |
| S4 | Keyboard shortcut `/` (and `Ctrl+K`) focuses the search field from anywhere; `Esc` in the field clears it | | **NEW** |
| S5 | Query is kept in the URL (`?q=`), so reload, back/forward and bookmarks work | | old |
| S6 | Stale responses are ignored (only the latest request may update the list) | | old |
| S7 | Search mode switch: *All* (hybrid) / *Exact text* (`GET /searchFullText?q=`) | Exact mode helps for invoice numbers when semantic hits would only add noise | **NEW** (endpoint existed, UI did not use it) |

| S8 | Filters for a search: file type, modified from/until (whole days, inclusive), tag. Opened from a *Filters* button next to the result count, applied as removable chips, kept in the URL (`&ext=`, `&from=`, `&to=`, `&ftag=`), validated (start after end shows an inline error); the no-results state offers *Clear filters*. Apply to both modes (`/searchFiles` and `/searchFullText` take `extension`, `modifiedAfter`, `modifiedBefore`, `tag`) | ported from main's Next.js filter bar (tag filter **NEW** in the UI) |

## 2. Results list

| # | Function | Status |
|---|---|---|
| R1 | Result count ("12 results for …" / "12 files tagged …") | old |
| R2 | Each result: file-type icon, file name, folder path (shortened, full path on hover), summary (2 lines), first tags, last-modified date | old (tags + date in list are **NEW**) |
| R2b | Each result shows why it matched: a short excerpt (highlighted terms for full-text hits, the best-matching passage for semantic hits), the page of that passage ("p. 3") and its similarity ("82% match") when known | **NEW**, **API NEW** `snippet`, `page`, `score` on `FileMetadataDto` |
| R3 | Files that are extracted but not yet indexed (no summary) show "Not summarized yet" instead of a blank | **NEW** |
| R4 | Click or Enter selects a result and shows its details; ↑/↓ move the selection; the first result is selected by default on wide screens | old (keyboard **NEW**) |
| R5 | The selected result is visibly highlighted and announced (`aria-selected`) | old |

## 3. File details

| # | Function | Status |
|---|---|---|
| D1 | File name, full path, file type, last modified; the selected file is kept in the URL (`&file=`) | old (deep link **NEW**, **API NEW** `GET /files/metadata?path=`) |
| D2 | Copy path button (the browser cannot open local paths) | **NEW** |
| D3 | Open the original file in a new tab (PDF, image, text are shown inline by the browser) | **NEW**, **API NEW** `GET /files/original?path=` — only paths known to Quanta are served |
| D4 | AI summary | old |
| D5 | Tags as clickable chips → show all files with that tag | old |
| D6 | Edit tags: inline comma-separated input, Save/Cancel, Enter saves, Esc cancels, duplicates removed; saved via `POST /updateTags?path=` (text/plain body); error shown inline on failure | old (keyboard **NEW**) |
| D7 | Related topics as clickable chips → runs a search for that topic (relations navigation) | **NEW** (old UI displayed relations but did nothing on click) |
| D8 | Extraction info: status, method (vision / pdf-text / mixed / tika / image-description), model, page count, extracted at, path of the `.quanta.txt` | **NEW**, **API NEW** `GET /extraction/file?path=` |
| D9 | View the extracted text (the `.quanta.txt` body; page markers shown as page separators), with copy button; long text scrolls in its own area | **NEW**, same endpoint |
| D10 | Error message of a failed/conflicting extraction shown in the detail | **NEW** |
| D11 | On wide screens the detail is a side panel next to the list; on narrow screens it opens as a full-screen sheet with a Back button (Esc closes) | old (sheet behavior **NEW**) |

## 3b. Ask (chat over the indexed files)

Ported from main's Next.js `/chat` page (see `PRD.md`). The backend answers from the text of the best-matching passages (vector chunks + full-text hits), not just summaries.

| # | Function | Status |
|---|---|---|
| C1 | *Ask* tab (`?view=ask`): conversation log (`role="log"`, `aria-live`), multi-line input; Enter sends, Shift+Enter adds a line | ported |
| C2 | The whole conversation is sent with each question, so follow-ups work; it is kept only in the open tab (also while switching tabs), *New conversation* clears it | ported (*New conversation* **NEW**) |
| C3 | Pending answer shown as "Thinking…" (local models can take a minute); errors inline with *Try again*, which resends without duplicating the question | ported (retry **NEW**) |
| C4 | Each answer lists as chips only the files whose passages were used, with the page ("report.pdf, p. 3"); a chip opens that file's details in the Search view | ported (navigation **NEW**, page **API NEW** `sources[].page`) |
| C5 | Empty state with example questions (German and English); hint that answers come from the local model and should be checked | **NEW** |
| C6 | When an answer arrives while another tab is open, a toast says it is ready | **NEW** |

## 3c. Cases (Counterpart)

Off unless `quanta.counterpart.enabled` is set; the tab then says how to switch it on. Method and limits:
[counterpart.md](counterpart.md). Adding letters and mail import: [mail.md](mail.md).

| # | Function | URL |
|---|---|---|
| K1 | Overview (`?view=cases`): state in one sentence, both sides on a time axis, *They owe you* / *You owe them*, *Worth a look* (new letters, cases without an answer, last days to cancel within 45 days), list of cases, progress of a running analysis | |
| K2 | *Add letters* or drop files anywhere on the page; *Fetch mail* if a mailbox is set up; errors of the mail import are shown here | |
| K3 | Check suggestions one by one next to the document, with keys C, O, D, E, X, S | `&act=review` |
| K4 | Case: two-sided timeline, quotes that open the document at the passage, notes and calls, own deadlines, correct author or case, join and close | `&case=` |
| K5 | Ask about a case, find gaps; every point with its passage, or a statement that nothing was found | |
| K6 | Reminder letter from templates (German/English, three tones), open in the mail program, *I have sent it* | `&act=letter&duty=` |
| K7 | Request for stored data (Article 15 GDPR) | `&act=request` |
| K8 | Printable record; download of all originals as a ZIP | `&act=record` |
| K9 | Who keeps their word: dates kept, delays and reply times per organisation | `&act=orgs` |
| K10 | Contracts: twelve-month overview, cost per month, suggestions to check, own entries, ended contracts | `&act=contracts` |
| K11 | Cancellation letter from a template, *I have sent it* | `&act=cancel&duty=-<contract id>` |
| K12 | Calendar feed `/counterpart/calendar.ics` | |

Rules: suggestions always look different from confirmed entries; every suggestion shows its passage; saving offers *Undo*
where the action can be undone; text from documents and models is only inserted as text nodes.

## 4. Tags

| # | Function | Status |
|---|---|---|
| T1 | Search by tag via `GET /searchByTag?tag=`, URL `?tag=` | old |
| T2 | Browse all tags with file counts (tag overview, most used first) — entry point when you don't know what to search for | **NEW**, **API NEW** `GET /tags` |
| T3 | Active tag filter is shown as a removable chip above the results | **NEW** |

## 5. Extraction status (pipeline)

| # | Function | Status |
|---|---|---|
| E1 | Status indicator in the header: idle / running (with done/total) / disabled; polls `GET /extraction/status` (every 3 s while running, every 30 s otherwise, paused while the tab is hidden) | **NEW** |
| E2 | Status page/panel: counts per status DONE, FAILED, UNSUPPORTED, SKIPPED, CONFLICT; running flag, current file, progress bar done/total, run started at | **NEW** |
| E2b | Indexing stage (summary, tags, embeddings) shown as its own step after extraction: running/idle/off, progress done/total, current file, last run result (indexed / moved / removed / failed); the header pill says "Indexing n / m" while it runs | **NEW**, **API NEW** `GET /indexing/status` |
| E3b | "Re-index all" button next to it (after a confirmation): `POST /indexing/run?force=true` creates summary, tags and embeddings of every file again, e.g. after changing models or prompts; 202 → "Re-indexing started", 409 → the server's reason; disabled while a run is active | **NEW**, **API NEW** |
| E3 | "Run pipeline now" button (extraction, then indexing) → `POST /extraction/run`; 202 → "Run started", 409 → show the server's reason (already running / disabled); button disabled while running | **NEW** |
| E4 | List of files with a problem status (FAILED, CONFLICT; also UNSUPPORTED, SKIPPED on demand) with relative path, error message, extracted-at; click opens the file detail | **NEW**, **API NEW** `GET /extraction/files?status=&limit=` |
| E5 | Short explanation of what each status means (e.g. CONFLICT = source changed after the `.quanta.txt` was edited by hand) | **NEW** |

## 6. States and feedback

| # | Function | Status |
|---|---|---|
| F1 | Welcome state (no query): short explanation, example queries, link to tag overview | old (examples **NEW**) |
| F2 | Loading: skeleton rows, `aria-busy`, search button shows progress | old |
| F3 | No results: message + suggestions (try exact mode, other words, browse tags) | old |
| F4 | Error: inline message with retry; network errors distinguished from server errors | old (retry **NEW**) |
| F5 | Toasts for transient confirmations (tags saved, path copied, run started) via an `aria-live` region | **NEW** |

## 7. Appearance and accessibility

| # | Function | Status |
|---|---|---|
| A1 | Light and dark theme; follows the OS by default, manual toggle (System/Light/Dark) remembered in `localStorage` | **NEW** (old UI was dark only) |
| A2 | Responsive from 360 px phones to wide desktop, no horizontal scrolling | old |
| A3 | Full keyboard operation, visible focus rings, skip link, landmarks, labels on icon buttons | **NEW** |
| A4 | WCAG AA contrast in both themes; `prefers-reduced-motion` respected | **NEW** |
| A5 | Works fully offline: all JS/CSS/icons/fonts are served by Quanta (system font stack, inline SVG icons) | **NEW** |
| A6 | UI text English; content (summaries, OCR text) is shown as-is in its language; dates formatted with the browser locale | old |

## 8. Out of scope

Authentication (Quanta still has none — run it on localhost or a trusted network only),
editing the extracted text in the browser (edit the `.quanta.txt` file; Quanta keeps manual edits),
pagination (backend returns at most a few dozen results), i18n of the UI text.

## 9. Technical decisions

- **Static single page + vanilla JS, served by Quarkus** from
  `backend/src/main/resources/META-INF/resources/` (`index.html` with the icon sprite, `app/app.css`, and the ES modules
  `app/app.js`, `counterpart.js`, `contracts.js`, `letter.js`, `insights.js`). The backend already exposes a clean JSON API used by tests and other
  clients, so the UI renders client-side from that API instead of duplicating the rendering in
  Qute templates; no new Quarkus extension and no Node build step are needed. The app is
  a few ES modules (no framework, no third-party JS), so there is nothing to vendor and nothing
  that could phone home.
- Same origin as the API → the CORS filter and `quarkus.http.cors.*` are removed.
- Icons: a small inline SVG sprite (Lucide-style strokes, MIT-compatible paths drawn for this
  project). Fonts: system font stack (`system-ui`, `Segoe UI`, …) and `ui-monospace` for paths.
- New read-only endpoints (all JSON):
  - `GET /tags` → `[{ "tag": "finance", "count": 4 }]`, sorted by count desc, then name.
  - `POST /indexing/run?force=false` → 202 (started in the background) or 409; `force=true` re-indexes every file.
  - `GET /indexing/status` → `{ enabled, running, currentFile, done, total, startedAt, finishedAt, lastResult{indexed, renamed, deleted, failed, skipped} }`;
    `total` counts the planned steps (deletions, renames, files to index) and is 0 while the run is planning.
  - `POST /chat` → `{ answer, sources[{ name, path, page }] }` (sources only for files whose passages were used);
    `GET /searchFiles` results carry `snippet`, `page` and `score` in addition to the file fields. This branch adds the
    same filter parameters to `GET /searchFullText`.
  - `GET /extraction/files?status=FAILED&limit=200` → `[{ sourcePath, relativePath, status, error, method, extractedAt }]`.
  - `GET /extraction/file?path=` → `{ sourcePath, relativePath, status, method, model, pageCount, extractedAt, outputPath, error, text }`; 404 if unknown.
  - `GET /files/metadata?path=` → one `FileMetadataDto` (also for extracted-but-not-indexed files),
    used for deep links (`&file=`) and for opening files from the pipeline problem list; 404 if unknown.
  - `GET /files/original?path=` → the original file bytes (content type probed), only for paths
    that exist in `extraction` or `file_metadata`; 404 otherwise.

## 10. Visual design (ui-ux-pro-max)

Design system generated with the `ui-ux-pro-max` skill (query "document search productivity tool
minimal", density 6, motion 3) and adapted:

- **Style:** flat, content-first, calm. No gradients or glow, 1 px borders instead of heavy
  shadows, 150–200 ms colour/opacity transitions only, no layout-shifting hover effects.
- **Colour tokens** (semantic CSS custom properties, separate values per theme):
  - Primary teal — light `#0F766E` (white text 5.5:1; the suggested `#0D9488` fails AA for
    small text), dark `#2DD4BF` on dark text.
  - Neutral slate surfaces: light background `#F6F8F9`, surface `#FFFFFF`, text `#0F172A`,
    muted `#475569`; dark background `#0B1214`, surface `#121C1F`, text `#E3ECEC`, muted `#9DB0B2`.
  - Status colours with text labels (never colour alone): DONE green, FAILED red,
    CONFLICT amber, UNSUPPORTED / SKIPPED slate.
- **Typography:** the suggested Plus Jakarta Sans would have to be downloaded; to stay fully
  offline and dependency-free the UI uses the system UI font stack (Segoe UI Variable on
  Windows) with a 16 px base, 1.5 line height, and `ui-monospace` for paths and OCR text.
- **Layout:** sticky header (logo, search, pipeline status pill, theme toggle) and five views —
  *Search*, *Ask*, *Cases*, *Tags*, *Pipeline* — switched via tabs and the URL (`?q=`, `&mode=exact`, `?tag=`,
  `?view=ask|cases|tags|pipeline`, `&ext=&from=&to=&ftag=` for filters, `&file=` for the selected file). Search view: results list (≈ 40 %) +
  detail panel on ≥ 960 px; below that the detail opens as a full-screen sheet.
- **Spacing:** 4 px base scale (4/8/12/16/24/32/48), 44 px minimum targets, 8 px gaps.
- **Accessibility:** skip link, landmarks, `aria-live` for result counts and toasts,
  2 px focus outline with offset in both themes, `prefers-reduced-motion` disables
  transitions/skeleton shimmer.
