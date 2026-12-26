<p align="center">
    <img src="./resources/logoTitle.png" alt="Quanta">
</p>

# Quanta

**Your own documents, finally findable, on your own computer.** Quanta reads a folder of scans, photos, PDFs, Office files
and e-mails, makes everything searchable, answers questions about it, and keeps track of who promised you what by when.

With the default setup the AI models run on your machine and your documents never leave it. No account, no cloud,
nothing loaded from the internet in the browser.

**[See the website](https://johannesrabauer.github.io/quanta/)** for a quick look.

![The Cases page: open deadlines and what needs attention, with invented example letters](docs/images/cases.png)

## What it does

| Tab | What you can do there |
|---|---|
| **Search** | Find a file by an exact term (an invoice number, a name) or by describing it. Filter by type, date and tag, and see the passage that matched |
| **Ask** | Ask a question in your own words. The answer names the files and pages it is based on |
| **Cases** | Keep your own file on companies, landlords, insurers and authorities: see below |
| **Tags** | Browse by the topics Quanta found, and correct them |
| **Pipeline** | See what has been read, what failed and why, and start a run |

Scans and photos are read by a local vision model. Every file also gets a plain text copy (`scan.pdf.quanta.txt`) that you
can use without Quanta. Your originals are never changed.

### Cases: every organisation has a file on you, this is yours on them

- **Deadlines on both sides.** Letters, mails and call notes are sorted into cases, with who has to do what by when.
- **Contracts.** What they cost per month and the last day to cancel each one, over the next twelve months.
- **Letters.** Reminders that quote their own words, cancellations, and requests for the data they hold about you, from
  templates in German and English. Quanta never sends anything itself.
- **Proof.** Ask about a case, find questions they never answered, print the record or download it with all originals.
- **Getting letters in.** Import mail from your mailbox (read-only), or drop photos and PDFs on the page.
- **Calendar.** Subscribe to your deadlines and last days to cancel.

![The Contracts page: the last days to cancel over the next twelve months](docs/images/contracts.png)

*All letters, people and companies in the pictures are invented.*

Each suggestion comes with the passage it was taken from, and **nothing counts until you confirm it**: the model makes
mistakes. So far this part has only been tested with invented documents. In the last test on unseen ones it found 13 of 13
contracts, with 97 of 104 details right and 2 false alarms ([contracts](experiments/contracts/README.md),
[deadlines](experiments/counterpart/README.md)). It is no legal advice.

Cases is **off by default**. To switch it on: [docs/counterpart.md](docs/counterpart.md).

## Quick start

You need [Docker](https://docs.docker.com/get-docker/), and for local models an NVIDIA graphics card that Docker can use
(developed on 6 GB of graphics memory and 16 GB of RAM). Without one, use the OpenAI setup.

```powershell
git clone https://github.com/JohannesRabauer/quanta.git
cd quanta
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up -d --build
```

Then open **http://localhost:8080**. The first start downloads several GB of models, so it takes a while;
`docker logs -f ollama-quanta` shows the progress. Quanta begins with the sample files in `resources/demo-files`.

### Use your own documents

Copy `.env.example` to `.env`, set your folders, and run the same command again:

```
QUANTA_DOCUMENTS_PATH=D:/Documents
QUANTA_EXTRACTED_PATH=D:/Quanta/extracted
QUANTA_DB_PATH=D:/Quanta/db
```

Use a **separate database folder for each documents folder**. To get the Cases tab as well, add your own names and addresses:

```
QUANTA_COUNTERPART_ENABLED=true
QUANTA_COUNTERPART_ME=Mara Vogt,mara@vogt.example
```

Expect about 10 to 30 seconds per scanned page. A big archive can take days the first time; it can be interrupted at any
point, and the newest files come first.

### With OpenAI instead of local models

Set `OPENAI_API_KEY` in your shell, then:

```powershell
docker compose -f docker-compose.yml -f docker-compose.openai.yml up -d --build
```

This **sends the text and page images of your documents to OpenAI**. Switching between the two needs a new index: see
[docs/configuration.md](docs/configuration.md#switching-between-ollama-and-openai).

## Good to know before you use it

- **There is no login.** Whoever can open the page sees everything. That is why it only listens on your own computer;
  open it to the network only if you trust everyone in it.
- **Back up two folders:** the database (your confirmations, notes and tags) and the inbox (imported mail and letters you added).
- **It is under development.** Expect changes on `main`, and check answers and suggestions against the document.

## Documentation

| Guide | About |
|---|---|
| [docs/counterpart.md](docs/counterpart.md) | Cases, deadlines and contracts: setup, method, limits |
| [docs/mail.md](docs/mail.md) | Importing mail and adding letters |
| [docs/configuration.md](docs/configuration.md) | All settings, Docker notes, backup, search tuning |
| [docs/extraction-spec.md](docs/extraction-spec.md) | How files are read, and the `.quanta.txt` format |
| [docs/frontend-functional-spec.md](docs/frontend-functional-spec.md) | Every function of the web interface |
| [backend/README.md](backend/README.md) | Developing and testing |
| [agent.md](agent.md) | Overview of the code and the API, also for AI assistants |
| [experiments/](experiments/) | How well the recognition works, measured on invented documents |

Quanta was started in [live coding sessions on YouTube](https://www.youtube.com/playlist?list=PLiY7ZRy4r3yYG-MiSm1JrSfVf-OkUozDS).

## How it is built

```mermaid
flowchart LR
    Files[Your folder] --> Extract
    Mail[Mailbox, read-only] --> Inbox[Inbox folder]
    Browser -->|letters you add| Inbox
    Inbox --> Extract
    subgraph Quanta [Quarkus backend with built-in web UI]
        Extract[Read: text layer, Tika or vision model] --> Index[Index: summary, tags, embeddings]
        Index --> Cases[Cases: deadlines and contracts, optional]
    end
    Extract --> DB[(PostgreSQL + pgvector)]
    Index --> DB
    Cases --> DB
    Quanta <--> Models[Ollama or OpenAI]
    Browser <--> Quanta
```

Java 21, Quarkus, LangChain4j, jOOQ and Flyway; the web interface is plain HTML, CSS and JavaScript without a build step.

## Troubleshooting

- Backend fails to start: read `docker logs backend-quanta`.
- Backend keeps failing with connection errors to the model: `docker compose up` was started without the Ollama or OpenAI file. Use both `-f` options as shown above.
- No **Cases** content: it is off by default, and `QUANTA_COUNTERPART_ME` is required. The tab says what is missing.
- Postgres connection issues: make sure the database container is healthy (`docker ps`).
- Embeddings or model errors: check the Ollama container logs (`docker logs ollama-quanta`) and run `docker exec ollama-quanta ollama list` to verify the models are present (they are stored in `ollama/data`).
- Backend container stays in `starting`/`waiting`: it waits for a healthy Ollama, which only happens after all models are downloaded — follow `docker logs -f ollama-quanta`.
- Web UI shows a different app on port 8080: another program already holds that port. Set `QUANTA_HTTP_PORT` (e.g. `8090`) and open that port instead.

If you hit an issue not covered here, open an issue with the failure logs and steps to reproduce.

## Contributing

Contributions are welcome. If you plan to add features or fix bugs:

1. Open an issue to discuss the change.
2. Create a feature branch from `main`.
3. Provide tests where appropriate (backend unit/integration tests; check UI changes in the browser in light and dark mode).
4. Send a pull request referencing the issue.

## License

Copyright 2025-2026 Johannes Rabauer. Quanta is open source under the [GNU Affero General Public License, version 3](LICENSE)
(AGPL-3.0). You may use, change and share it, also commercially. If you pass on a changed version or let others use it over a
network, you must give them its source code under the same licence. The parts Quanta builds on (such as Quarkus,
PostgreSQL and the AI models) have their own licences.
