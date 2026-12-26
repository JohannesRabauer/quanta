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

Then restart Quanta (command in the [README](../README.md#quick-start)) and open the **Cases** tab. All documents in scope
are read once more; the local model takes about ten seconds for each, so begin with a small folder.

![Checking a suggestion next to the document](images/check.png)

Mail can be imported from your mailbox, and letters can be dropped on the page: [mail.md](mail.md). Both are always in
scope, whatever `QUANTA_COUNTERPART_FOLDER` says. E-mails can also be `.eml` or `.msg` files in the watched folder. Phone
calls are logged in the case. E-mails that were extracted before the sender, date and subject
were kept have to be extracted again: delete their `.quanta.txt` files.

## What you can do

- **Overview:** where things stand in one sentence, both sides on one time axis, and two lists: they owe you, you owe them.
- **Worth a look:** letters that came in since you last marked them as read, and cases where you wrote last and nobody
  has answered for two weeks.
- **Who keeps their word?** For every organisation: dates kept, typical delay, typical time to reply. Pure arithmetic on
  confirmed deadlines and letter dates; "Lindner GmbH" and "Hausverwaltung Lindner" count as different organisations.
- **Ask about a case:** answers from the letters and notes of this case only, each point with the passage that proves it.
  If nothing can be proven, it says so.
- **Find gaps:** which of your questions they never answered, and where two of their statements do not fit together.
- **What do they have on you?** A letter that asks an organisation for the data it has stored about you (Article 15
  GDPR), from a template in German or English. "I have sent it" adds their deadline of one month.
- **Download all:** the original files of a case in order as a ZIP, with an index of dates, deadlines, notes and
  SHA-256 checksums, for a lawyer, a tenants' association or an ombudsman.
- **Check suggestions** one by one next to the document. Keys: C correct, O correct but
  for the other side, D already done, E change, X ignore, S later.
- **Case:** the correspondence as a two-sided timeline. A click on a quote shows it in the document. Log calls and
  notes, add deadlines of your own, correct who wrote a document, move documents, join or close cases.
- **Write a reminder:** a letter in German or English, in three tones, made from templates with the quotes and dates of
  the case. No model writes in it and Quanta sends nothing; it opens in your mail program. "I have sent it" keeps the
  letter in the record and sets the new deadline; the date that was missed first is kept.
- **Print the record:** dates, chronology, quotes and file names on paper or as PDF.
- **Contracts:** the contracts found in your documents, what they cost per month, and the last day to cancel each one,
  over the next twelve months. 45 days before that day they also appear under "Worth a look". Contracts can be added by hand.
- **Write a cancellation:** a template in German or English for the date worked out. "I have sent it" takes the contract
  off the radar and, if it belongs to a case, keeps the letter there and expects a written confirmation within two weeks.
- **Calendar:** `/counterpart/calendar.ics` holds the confirmed deadlines and the last days to cancel confirmed
  contracts (with a reminder three weeks before), to import or to subscribe to.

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
6. "Sie erhalten 900 Euro bis …" is a promise of the writer, whatever the model says about who has to act.
7. `ContractAnalyst`: only for documents that name a length of time or speak of cancelling, and not for your own mails.
   The model names start, end, term, notice, renewal and price; `ContractFinder` looks for the sentence or table line
   that says so (`Clauses`) and drops every value for which there is none. A second question settles whose contract it
   is: adverts and other people's contracts are left out. Of long terms and conditions the model sees the beginning and the
   passages about duration and cancellation.

`ContractTerms` then works out the last day to cancel; no model is involved. The full notice period lies between that day
and the end of the contract: three months before 31 March is 31 December. A renewed contract counts from its first
end. If the start or the notice period is missing, the page asks for it instead of guessing a date.

On request, never in the background (`CaseInsightService`, prompts in `CaseAssistant`): the record of a case goes to the
model, and code looks up every quote it returns. Your questions are found by code (sentences ending in a question mark).
A found answer and a found contradiction each get a second look at just the two sentences, because the model takes any
sentence on the topic for an answer. A long case is cut to what fits: first what shares words with the question, then
the newest.

Everything found is a suggestion. It becomes a deadline only when you confirm it. Later runs never overwrite your
decisions, and documents you worked with are kept when their file disappears.

Tables: `counterpart_case`, `counterpart_document`, `counterpart_obligation`, `counterpart_note`, `counterpart_contract` (V3 to V6 migrations).
API: see `CounterpartResource` and `ContractResource`.

The model is the named chat model `counterpart` (`quarkus.langchain4j.ollama.counterpart.chat-model.model-name`), by
default the one used for indexing. With the OpenAI profile, documents are sent to OpenAI.

## Known limits

- A period counts from the date of the document, not from the day it arrived. Public holidays are ignored.
- Two matters with the same organisation can still end up in one case; "Correct…" moves a document, on request with
  the others that carry the same file number.
- For letters and notes the model decides who wrote them and is sometimes wrong; then the side of an obligation is
  wrong too. "Correct…" > "I wrote this" turns both around. E-mails are not affected.
- "Find gaps" misses things: in a test it found 2 of 4 planted contradictions (`experiments/counterpart`). Treat it as a
  hint where to read again.
- Contracts: the dates follow from the document alone. Statutory rights are not considered (in Germany, for example, many
  consumer contracts made since March 2022 can be cancelled monthly after the first term), nor are special rights to
  cancel, later changes to a contract, or a term that began anew when you switched tariffs. Check the quoted passages before you
  confirm a contract, and send a cancellation well before the last day: it has to arrive by then.
- No accounts: like the rest of Quanta, anyone who can open the page sees everything. No legal advice.
