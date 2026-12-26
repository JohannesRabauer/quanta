# Counterpart (Cases tab)

Every organisation has a file on you; Counterpart keeps yours on them. It sorts letters, e-mails and call notes into
cases and collects who has to do what by when, each with the passage that says so.

## Switch it on

Off by default. In `.env` (Docker) or as environment variables:

| Variable | Meaning |
|---|---|
| `QUANTA_COUNTERPART_ENABLED=true` | Switch it on |
| `QUANTA_COUNTERPART_ME=Mara Vogt,mara@vogt.example` | Your names and mail addresses. Required: they tell your own mail from everyone else's. The first entry is the name given to the model |
| `QUANTA_COUNTERPART_FOLDER=mail` | Only this subfolder of your documents. Recommended: every document costs two or more model calls |

E-mails are `.eml` or `.msg` files in the watched folder. For a phone call, save a short text file. E-mails that were
extracted before the sender, date and subject were kept have to be extracted again: delete their `.quanta.txt` files.

## What you can do

- **Overview:** where things stand in one sentence, both sides on one time axis, and two lists: they owe you, you owe them.
- **Check suggestions** one by one next to the document. Keys: C correct, O correct but
  for the other side, D already done, E change, X ignore, S later.
- **Case:** the correspondence as a two-sided timeline. A click on a quote shows it in the document. Log calls and
  notes, add deadlines of your own, correct who wrote a document, move documents, join or close cases.
- **Write a reminder:** a letter in German or English, in three tones, made from templates with the quotes and dates of
  the case. No model writes in it and Quanta sends nothing; it opens in your mail program. "I have sent it" keeps the
  letter in the record and sets the new deadline; the date that was missed first is kept.
- **Print the record:** dates, chronology, quotes and file names on paper or as PDF.
- **Calendar:** `/counterpart/calendar.ics` holds the confirmed deadlines, to import or to subscribe to.

## How it works

`ExtractionRunFinished` -> indexing -> `CounterpartService`, one document at a time in date order:

1. `CounterpartAnalyst.sort`: existing case, new case or none, given the 40 most recently used cases.
2. `CounterpartAnalyst.obligations`: quote, action, actor and date, from the mail without the text it answers.
3. `CounterpartService.check` keeps only what can be proven:
   - the quote must be in the document (`QuoteFinder`), and the date must be in the quote (`DueDates`) or follow from a
     period in it, counted from the date of the document (`Periods`: "innerhalb von 14 Tagen", "by Friday");
   - who has to act follows from the writer (for e-mails: the header) and from whether it is a promise or a request;
   - a known file number or mail thread decides the case; customer numbers do not count. A document with a proven
     deadline always gets a case.
4. `CounterpartAnalyst.judge`: code finds every sentence with a deadline (`DeadlineSentences`); for those the model did
   not report, it is asked who has to act.
5. `CounterpartAnalyst.compare`: a second look before a document with a new file number joins an existing case.

Everything found is a suggestion. It becomes a deadline only when you confirm it. Later runs never overwrite your
decisions, and documents you worked with are kept when their file disappears.

Tables: `counterpart_case`, `counterpart_document`, `counterpart_obligation`, `counterpart_note` (V3 and V4 migrations).
API: see `CounterpartResource`.

The model is the named chat model `counterpart` (`quarkus.langchain4j.ollama.counterpart.chat-model.model-name`), by
default the one used for indexing. With the OpenAI profile, documents are sent to OpenAI.

## Known limits

- A period counts from the date of the document, not from the day it arrived. Public holidays are ignored.
- Two matters with the same organisation can still end up in one case; "Correct…" moves a document, on request with
  the others that carry the same file number.
- For letters and notes the model decides who wrote them and is sometimes wrong; then the side of an obligation is
  wrong too. "Correct…" > "I wrote this" turns both around. E-mails are not affected.
- No contradiction detection yet: the local 4B model reports far too many false ones (`experiments/counterpart`).
- No accounts: like the rest of Quanta, anyone who can open the page sees everything. No legal advice.
