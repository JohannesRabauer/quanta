"""Compares results/*.json with the answer key: python score.py [-v] [unseen|holdout]

Sorting: every real case is paired with the one predicted case that shares most documents with it (one to one).
A document is right if it sits in the paired case, or in no case when it belongs to none. Everything else is a
correction the user would have to make.
Obligations: right if document, side (me/them) and due date all match.
Contradictions: right if the pair of documents matches.
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent


def pair_cases(gold, placed):
    overlap = {}
    for file, case in gold.items():
        if case and placed.get(file):
            key = (case, placed[file])
            overlap[key] = overlap.get(key, 0) + 1
    pairs, used = {}, set()
    for (case, cid), _ in sorted(overlap.items(), key=lambda item: -item[1]):
        if case not in pairs and cid not in used:
            pairs[case] = cid
            used.add(cid)
    return pairs


def compare(found, wanted):
    return found & wanted, wanted - found, found - wanted


def main():
    verbose = "-v" in sys.argv
    base = next((HERE / name for name in ("unseen", "holdout") if name in sys.argv), HERE)
    gold = json.loads((base / "gold.json").read_text(encoding="utf-8"))
    keys = {d["file"]: d.get("key", d["file"]) for d in gold["documents"]}
    truth = {d["file"]: d["case"] for d in gold["documents"]}
    for path in sorted((base / "results").glob("*.json")):
        result = json.loads(path.read_text(encoding="utf-8"))
        placed = result["placed"]
        pairs = pair_cases(truth, placed)
        wrong = [f for f, case in truth.items() if placed.get(f) != (pairs.get(case, "missing") if case else None)]

        duties = compare({(o["file"], o["who"], o["due"]) for o in result["obligations"]},
                         {(o["file"], o["who"], o["due"]) for o in gold["obligations"]})
        clashes = compare({tuple(sorted((c["file_a"], c["file_b"]))) for c in result["contradictions"]},
                          {tuple(sorted(c["files"])) for c in gold["contradictions"]})

        print(f"\n{result['model']}")
        print(f"  sorting         {len(truth) - len(wrong)}/{len(truth)} right, {len(wrong)} corrections "
              f"({len(wrong) / len(truth):.0%}; limit 20%)")
        for label, (hit, missed, extra) in (("obligations", duties), ("contradictions", clashes)):
            print(f"  {label:<15} {len(hit)}/{len(hit) + len(missed)} found, {len(extra)} wrong or extra")
        print(f"  quotes          {len(result.get('rejected_quotes', []))} rejected because they are not in the source")
        if verbose:
            print("  misplaced:", [(keys[f], truth[f], placed.get(f)) for f in wrong])
            for label, (_, missed, extra) in (("obligations", duties), ("contradictions", clashes)):
                show = lambda items: [tuple(keys.get(x, x) for x in item) for item in sorted(items)]
                print(f"  {label} missed: {show(missed)}\n  {label} extra:  {show(extra)}")


if __name__ == "__main__":
    main()
