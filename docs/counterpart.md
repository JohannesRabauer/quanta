# Counterpart (Cases tab)

Every organisation has a file on you; Counterpart keeps yours on them. It sorts letters, e-mails and call notes into
cases and collects who has to do what by when, each with the passage that says so.

## Switch it on

Off by default. In `.env` (Docker) or as environment variables:

| Variable | Meaning |
|---|---|
| `QUANTA_COUNTERPART_ENABLED=true` | Switch it on |
| `QUANTA_COUNTERPART_ME=Mara Vogt,mara@vogt.example` | Your names and mail addresses. Required: they tell your own mail from everyone else's. The first entry is the name given to the model |
| `QUANTA_COUNTERPART_FOLDER=mail` | Only this subfolder of your documents. Recommended: every document costs two model calls |

E-mails are `.eml` or `.msg` files in the watched folder. For a phone call, save a short text file. E-mails that were
extracted before the sender, date and subject were kept have to be extracted again: delete their `.quanta.txt` files.

## How it works

`ExtractionRunFinished` -> indexing -> `CounterpartService`, one document at a time in date order:

1. `CounterpartAnalyst.sort`: existing case, new case or none, given the 40 most recently used cases.
2. `CounterpartAnalyst.obligations`: quote, action, actor and date.
3. `CounterpartService.check` keeps only what can be proven:
   - the quote must be in the document (`QuoteFinder`) and the date must be in the quote (`DueDates`);
   - who has to act follows from the writer (for e-mails: the header) and from whether it is a promise or a request;
   - a known invoice or file number decides the case, and a document with a proven deadline always gets one.

Everything found is a suggestion. It becomes a deadline only when you confirm it. Later runs never overwrite your
decisions, and documents you worked with are kept when their file disappears.

Tables: `counterpart_case`, `counterpart_document`, `counterpart_obligation` (`V3__counterpart.sql`).
API: `/counterpart/status`, `run`, `overview`, `cases/{id}`, `documents/case`, `obligations/{id}`, `source`.

The model is the named chat model `counterpart` (`quarkus.langchain4j.ollama.counterpart.chat-model.model-name`), by
default the one used for indexing. With the OpenAI profile, documents are sent to OpenAI.

## Known limits

- Dates must be written out: "within 14 days" is not recognised.
- Two matters with the same organisation can end up in one case; move the documents with "Move to…".
- For letters and notes the model decides who wrote them and is sometimes wrong; then the side of an obligation is
  wrong too. Correct it with "Change". E-mails are not affected.
- No contradiction detection yet: the local 4B model reports far too many false ones (`experiments/counterpart`).
- No accounts: like the rest of Quanta, anyone who can open the page sees everything. No legal advice.
