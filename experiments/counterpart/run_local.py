"""Runs the Counterpart pipeline with a local Ollama model and writes results/<name>.json.

  python run_local.py extract                 text of every document -> text/
  python run_local.py analyse [model]         cases and obligations -> results/
  python run_local.py contradictions [model] [own|gold]

Documents arrive one by one in date order, as they would in real life. For each one the model sees the
document and the list of cases opened so far; it never sees gold.json. Standard library only.
"""
import base64
import email
import email.policy
import json
import re
import sys
import time
import urllib.request
from datetime import timezone
from pathlib import Path

HERE = Path(__file__).parent
DOCS, TEXT, RESULTS = HERE / "documents", HERE / "text", HERE / "results"
OLLAMA = "http://localhost:11434/api/chat"
DEFAULT_MODEL = "qwen3-vl:4b-instruct"

# Same wording as VisionOcrService.PROMPT in the backend.
VISION_PROMPT = """Transcribe ALL readable text in this image exactly as written.
- Keep the original language (usually German or English). Never translate.
- Output Markdown; keep tables as Markdown tables and keep the reading order and structure.
- Output only the transcription: no commentary, no introduction, no code fences.
- Mark illegible parts with [?].
- If the image contains no meaningful text (e.g. a photo), answer with `NO_TEXT:` followed by one German sentence that describes the image."""

ANALYSE_SYSTEM = """You keep the case files of Mara Vogt ("me"). A case is ONE matter between Mara and one organisation \
or client, such as one repair, one refund, one invoice or one application. The same organisation can have several \
separate cases about different matters. Letters, e-mails and phone notes about the same matter belong to the same case.

Decide where the new document belongs:
- "existing": it continues one of the open cases; give its case_id.
- "new": it starts a matter that is not in the list.
- "none": advertising, newsletters, private messages and general information that need no follow-up.

Then list the obligations stated in the document: what someone promises to do, or is asked to do, BY A DATE.
- who = "me" if Mara has to do it, "them" if the organisation or client has to do it.
- due = the date as YYYY-MM-DD. Leave out anything without a date, and anything already done.
- quote = the exact words from the document, copied character by character, including the date.
Use only what the document says. Most documents contain zero or one obligation."""

ANALYSE_SCHEMA = {
    "type": "object",
    "properties": {
        "matter": {"type": "string", "description": "what this document is about, one short sentence"},
        "decision": {"type": "string", "enum": ["existing", "new", "none"]},
        "case_id": {"type": "string", "description": "id of the existing case, otherwise empty"},
        "organisation": {"type": "string"},
        "case_title": {"type": "string", "description": "short title of the matter"},
        "references": {"type": "array", "items": {"type": "string"}, "description": "invoice, booking or file numbers"},
        "obligations": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "quote": {"type": "string"},
                    "action": {"type": "string"},
                    "who": {"type": "string", "enum": ["me", "them"]},
                    "due": {"type": "string"},
                },
                "required": ["quote", "action", "who", "due"],
            },
        },
    },
    "required": ["matter", "decision", "case_id", "organisation", "case_title", "references", "obligations"],
}

CONTRADICTION_SYSTEM = """You check the documents of one case for contradictions by the ORGANISATION: two documents \
in which it states opposite facts, so that both cannot be true.
Not contradictions: a new appointment, a broken promise, a reminder, a changed plan, or Mara disagreeing with them.
For every contradiction give both documents and the exact words from each, copied character by character.
If there is none, return an empty list. Most cases have none."""

CONTRADICTION_SCHEMA = {
    "type": "object",
    "properties": {
        "contradictions": {
            "type": "array",
            "maxItems": 5,
            "items": {
                "type": "object",
                "properties": {k: {"type": "string"} for k in ("file_a", "quote_a", "file_b", "quote_b", "explanation")},
                "required": ["file_a", "quote_a", "file_b", "quote_b", "explanation"],
            },
        }
    },
    "required": ["contradictions"],
}


def ask(model, messages, schema=None, num_predict=1200):
    body = {"model": model, "messages": messages, "stream": False,
            "options": {"temperature": 0, "num_ctx": 8192, "num_predict": num_predict}}
    if schema:
        body["format"] = schema
    request = urllib.request.Request(OLLAMA, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=600) as response:
        return json.load(response)["message"]["content"]


def eml_text(path):
    """Same layout as TextExtractorService: header lines, blank line, body."""
    msg = email.message_from_bytes(path.read_bytes(), policy=email.policy.default)
    date = msg["Date"].datetime.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    return f"From: {msg['From']}\nTo: {msg['To']}\nDate: {date}\nSubject: {msg['Subject']}\n\n{msg.get_content().strip()}\n"


def extract(model=DEFAULT_MODEL):
    TEXT.mkdir(exist_ok=True)
    for path in sorted(DOCS.iterdir()):
        started = time.time()
        if path.suffix == ".eml":
            text = eml_text(path)
        elif path.suffix == ".jpg":
            image = base64.b64encode(path.read_bytes()).decode()
            text = ask(model, [{"role": "user", "content": VISION_PROMPT, "images": [image]}], num_predict=4096)
        else:
            text = path.read_text(encoding="utf-8")
        (TEXT / f"{path.name}.txt").write_text(text, encoding="utf-8")
        if path.suffix == ".jpg":
            print(f"{path.name}: {time.time() - started:.0f}s, {len(text)} chars", flush=True)


def normal(text):
    return re.sub(r"\s+", " ", re.sub(r"[*_#|]", "", text)).strip().lower()


def quoted(quote, text):
    """The quote really occurs in the source text (ignoring white space, case and Markdown marks)."""
    return len(normal(quote)) >= 8 and normal(quote).strip(" .") in normal(text)


def analyse(model=DEFAULT_MODEL):
    texts = {p.name[:-4]: p.read_text(encoding="utf-8") for p in sorted(TEXT.glob("*.txt"))}
    cases, placed, obligations, rejected = {}, {}, [], []
    started = time.time()
    for name, text in texts.items():
        listing = "\n".join(
            f"{cid}: {c['organisation']} | {c['title']} | references: {', '.join(c['references']) or '-'} | last: {c['last']}"
            for cid, c in cases.items()) or "(no cases yet)"
        t = time.time()
        answer = json.loads(ask(model, [
            {"role": "system", "content": ANALYSE_SYSTEM},
            {"role": "user", "content": f"Open cases:\n{listing}\n\nNew document:\n<<<\n{text}\n>>>"},
        ], ANALYSE_SCHEMA))
        cid = answer["case_id"].strip()
        if answer["decision"] == "none":
            cid = None
        elif answer["decision"] == "new" or cid not in cases:
            cid = f"C{len(cases) + 1}"
            cases[cid] = {"organisation": answer["organisation"], "title": answer["case_title"], "references": [], "files": []}
        if cid:
            case = cases[cid]
            case["files"].append(name)
            case["last"] = answer["matter"]
            case["references"] += [r for r in answer["references"] if r and r not in case["references"]]
        placed[name] = cid
        for o in answer["obligations"]:
            (obligations if quoted(o["quote"], text) else rejected).append({"file": name, **o})
        print(f"{name}: {cid} ({answer['decision']}), {len(answer['obligations'])} obligations, {time.time() - t:.0f}s", flush=True)

    save(model, {"model": model, "seconds": round(time.time() - started), "cases": cases, "placed": placed,
                 "obligations": obligations, "contradictions": [], "rejected_quotes": rejected})


def contradictions(model=DEFAULT_MODEL, grouping="own"):
    """Second step, on the saved result. grouping "gold" uses the correctly sorted cases instead of the model's own,
    which separates sorting mistakes from comparison mistakes."""
    texts = {p.name[:-4]: p.read_text(encoding="utf-8") for p in sorted(TEXT.glob("*.txt"))}
    result = json.loads(result_path(model).read_text(encoding="utf-8"))
    groups = {}
    if grouping == "gold":
        for d in json.loads((HERE / "gold.json").read_text(encoding="utf-8"))["documents"]:
            if d["case"]:
                groups.setdefault(d["case"], []).append(d["file"])
    else:
        groups = {cid: case["files"] for cid, case in result["cases"].items()}
    found, failed, started = [], [], time.time()
    for cid, files in groups.items():
        if len(files) < 2:
            continue
        content = "\n\n".join(f"=== {f} ===\n{texts[f]}" for f in files)
        raw = ask(model, [{"role": "system", "content": CONTRADICTION_SYSTEM},
                          {"role": "user", "content": content}], CONTRADICTION_SCHEMA)
        try:
            answers = json.loads(raw)["contradictions"]
        except json.JSONDecodeError:  # ran into the length limit; counts as nothing found for this case
            failed.append(cid)
            answers = []
        for c in answers:
            ok = (c["file_a"] != c["file_b"]
                  and all(c[f"file_{s}"] in texts and quoted(c[f"quote_{s}"], texts[c[f"file_{s}"]]) for s in "ab"))
            (found if ok else result["rejected_quotes"]).append(c)
        print(f"{cid}: {len(answers)} claimed{', answer cut off' if cid in failed else ''}", flush=True)
    result["contradictions"], result["cut_off"] = found, failed
    result["contradiction_seconds"] = round(time.time() - started)
    if grouping == "gold":
        result["model"] = model + " (contradictions on correctly sorted cases)"
        save(model + "-gold-cases", result)
    else:
        save(model, result)


def result_path(model):
    return RESULTS / (re.sub(r"[^\w.-]+", "_", model) + ".json")


def save(model, result):
    RESULTS.mkdir(exist_ok=True)
    path = result_path(model)
    path.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print("wrote", path.name)


if __name__ == "__main__":
    {"extract": extract, "analyse": analyse, "contradictions": contradictions}[sys.argv[1]](*sys.argv[2:])
