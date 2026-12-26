# Counterpart feasibility test (2026-12-26)

Can a model sort a household's mail into cases, find who owes what by when, and spot contradictions?
35 invented documents (German and English): 8 cases, 20 dated obligations, 4 contradictions, 4 unrelated mails.

| | Local `qwen3-vl:4b-instruct` | Claude subagent |
|---|---|---|
| Documents sorted correctly | 31/35 (11 % to correct) | 35/35 |
| Obligations found / wrong or extra | 13/20 / 13 | 20/20 / 0 |
| ... after dropping due dates that are not in the quote | 13/20 / 6 | 20/20 / 0 |
| Contradictions found / false alarms | 2/4 / 9 | 4/4 / 0 |
| ... on correctly sorted cases | 3/4 / 11 | - |

Limit set beforehand: at most 20 % of documents to correct.

- Local sorting has one mistake: two matters with the same landlord became one case (4 documents).
- The 6 remaining wrong local obligations only have the wrong side (me/them).
- Local contradictions are not usable: a missed appointment or a disagreement is reported as a contradiction.

## The finished module (`results/app-v1.json`)

The real app with the same local model, from the original files to the stored result (sorting took 92 s):
31/35 documents sorted correctly, 18/20 obligations found, 1 wrong. The four misplaced documents are the same merged
landlord matters as above. The gains come from two separate questions per document, asking "writer or reader?" instead
of "me or them?", checking dates against the quote, and file numbers deciding the case.
These are the documents the prompts were tuned on, so expect worse results on real mail.

## Limits

One run each; small, clean, invented data written by the same author as the prompts; printed letters only.
The subagent read all documents in one session, the local model got one call per document. E-mail text is produced by
`run_local.py` in the layout of `TextExtractorService`, not by the backend itself. The date rule was only measured
afterwards on the saved answers; it is not in `run_local.py`.

    python make_documents.py              # needs Pillow; Windows fonts
    python run_local.py extract           # needs the ollama-quanta container
    python run_local.py analyse
    python run_local.py contradictions
    python score.py -v
