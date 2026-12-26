# Contract radar: how well are contracts found? (2026-12-26)

Local `qwen3-vl:4b-instruct`, invented documents (German and English: letters, contract sheets, mails, long terms and
conditions). All three sets were written by agents that saw neither the prompts nor the code. Eight values per contract:
start, end, first term, notice, renewal, what happens afterwards, which days it can end on, price.

| Set | Contracts found | False alarms | Values right | Wrong | Left empty |
|---|---|---|---|---|---|
| `contracts` (24), first version | 8/16 | 0/8 | 54/64 | 4 | 6 |
| `contracts-holdout` (18), first run | 6/12 | 3/6 | 41/48 | 4 | 3 |
| **`contracts-final` (20), one run, nothing tuned on it** | **13/13** | **2/7** | **97/104** | **6** | **1** |

Expect the last row on real documents, or worse. The first two sets were used to improve the rules; afterwards all their
contracts were found, without false alarms. The two false alarms of the last set: a friend's gym contract described in a
private mail, and a confirmed cancellation that repeats the old terms. Two causes of wrong values in it were fixed after
that run, so later runs on it are no longer unseen.

What made the difference:

- The model names only values ("3 months"); code finds the sentence that proves each. Asked for quotes, the small model
  returned snippets that proved nothing.
- Two neighbouring sentences may prove a value together.
- A second question, "who has this contract?", keeps most adverts and other people's contracts out.

Run it again in `backend/` (needs Docker and an Ollama server with the model, about two minutes per set):

    QUANTA_MEASURE_OLLAMA=http://localhost:11434 QUANTA_MEASURE_SET=contracts-final \
      ./mvnw test -Djooq.codegen.skip=true -Dtest=ContractRecognitionIT

The report is written to `target/contract-recognition.txt`.
