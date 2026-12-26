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

## Version 2 (`app-v2.json` in each `results` folder)

Relative deadlines, a check of every sentence that names a deadline, and a second look before two matters are merged.
Three sets, all invented; `unseen` and `holdout` were written by agents that did not see the prompts or the code.

| Set | Documents sorted correctly | Obligations found | Wrong or extra |
|---|---|---|---|
| first 35 (prompts tuned on them) | 35/35 | 18/20 | 1 |
| `unseen`, first run | 26/30 | 18/23 | 2 |
| `unseen`, after improving the rules on it | 28/30 | 22/23 | 3 |
| **`holdout`, one run, nothing tuned on it** | **25/28** | **18/22** | **8** |

Expect the last row on real mail, or worse. In it all 22 deadlines were found, 4 of them for the wrong side (all in
plain sentences like "is installed by the end of November"), and 4 dates were no obligation. The three misplaced
documents are two matters with one insurer under one membership number. The holdout ran in the Docker image. Afterwards
two rules were corrected because of it (closed "from ... to", "fell due on 17 June"); it was not measured again.

    python score.py -v [unseen|holdout]

## "Find gaps" (contradictions and unanswered questions)

The first test gave up on contradictions. Now code checks both quotes, and a second question shows the model only these
two sentences. One run of the Docker image on every case with at least two documents:

| Set | Cases | Contradictions reported | Judged by reading them |
|---|---|---|---|
| first 35 | 8 | 4 | 2 of the 4 planted ones; the other 2 are broken promises (no technician came, refund not issued as said) |
| `unseen` and `holdout` (none are planted) | 12 | 4 | bill differs from estimate, x-ray billed twice, equipment that did arrive after all; 1 false alarm |

The last column is one reader's opinion, not an answer key. Unanswered questions are too rare in these sets to measure:
3 were found, all judged correctly.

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
