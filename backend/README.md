# Quanta backend

The Quarkus service behind Quanta: reads files, indexes them, answers searches and questions, runs the Cases analysis and
serves the web interface. What Quanta is and how to run all of it: [README](../README.md).

## Run it for development

You need a JDK 21 or newer and Docker. Start the database and Ollama without the backend container (repository root):

```powershell
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up -d --scale backend=0
```

Then in `backend/`:

```powershell
./mvnw quarkus:dev
```

Open http://localhost:8080. Changes to Java and to the web interface show up on reload. For OpenAI, set `OPENAI_API_KEY`,
use `docker-compose.openai.yml` and add `-Dquarkus.profile=openai`.

Swagger UI: http://localhost:8080/q/swagger-ui (dev mode only).

## Where things are

`src/main/java/dev/rabauer/quanta/backend/`:

| Package | What it does |
|---|---|
| `extraction` | Stage 1: text from files (text layer, Tika, vision model), `.quanta.txt` files, full-text index |
| `services` | Folder watcher, stage 2 (summary, tags, embeddings), search, chat |
| `counterpart` | Stage 3, optional: cases, deadlines, contracts ([how it works](../docs/counterpart.md#how-it-works)) |
| `inbox` | Mail import and letters added in the browser ([guide](../docs/mail.md)) |
| `resources` | REST endpoints for search, files, tags, chat and indexing |
| `storage` | Data access with jOOQ |

The web interface is in `src/main/resources/META-INF/resources/`: plain HTML, CSS and ES modules, no Node.js, no build step.
It loads nothing from other servers; keep it that way.

All endpoints are listed in [agent.md](../agent.md#-api-endpoints).

## Settings

`src/main/resources/application.properties`, or environment variables; see [docs/configuration.md](../docs/configuration.md).
Never commit passwords or API keys.

## Tests

```powershell
./mvnw test
```

```powershell
./mvnw verify
```

`verify` also runs the integration tests against a real Postgres (Testcontainers, needs Docker) and checks that the generated
jOOQ classes match the migrations. Use invented documents in tests: the repository is public.

How well the model recognises deadlines and contracts is measured separately, see
[experiments/counterpart](../experiments/counterpart/README.md) and [experiments/contracts](../experiments/contracts/README.md).

## Changing the database schema

Flyway applies `src/main/resources/db/migration/V*.sql` at startup. Databases from before Flyway are adopted as version 1
without touching their data.

1. Add `V<next>__description.sql`. Never edit a migration that has already been applied.
2. Generate the jOOQ classes again (needs Docker):

   ```powershell
   ./mvnw -Pjooq-regenerate generate-sources
   ```
3. Commit both. The generated classes in `src/main/jooq-generated/` are committed so that the Docker build works without a
   Docker daemon. If you forget, `./mvnw verify` fails. `-Djooq.codegen.skip=true` skips generation and check.

`embedding_chunks` is not in the migrations: the pgvector store creates it, because its dimension depends on the model.
