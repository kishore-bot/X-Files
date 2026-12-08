"""Teacher distillation: Gemini writes realistic documents and ideal Fily answers; Fily learns from them.

The app already finds dates, amounts, contacts and key points itself (FilyAnswers.kt). What still reaches the
350M model is the open question about a file: who, what, why, how, yes or no, compare, explain a part. This
script makes training rows for exactly that step, in the format train.py reads:

    user question -> getDocumentExcerpt(doc_1, 1500) -> the passages the app would retrieve -> grounded reply

Stages (each resumable; rerun to continue after a quota error):

    python distill_gemini.py models                      # list the Gemini models your key can use
    python distill_gemini.py documents --count 300       # Gemini writes varied, realistic documents
    python distill_gemini.py questions                   # Gemini writes spoken questions and ideal answers, then checks them
    python distill_gemini.py build --replay 400          # rows in Fily's format, filtered, split by document
    python distill_gemini.py all --count 300             # all of the above

The API key is read from GEMINI_API_KEY and never written anywhere. Output goes to data/distill/ (gitignored).
Only the standard library is used here, so this step runs on any machine with Python 3.10+, no GPU needed.
"""
import argparse
import hashlib
import json
import math
import os
import random
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "data" / "distill"
DOCUMENTS = OUT / "documents.jsonl"
QA = OUT / "qa.jsonl"
API = "https://generativelanguage.googleapis.com/v1beta"
# The app sends this much of the open file (FilySession.EXCERPT_CHARS); training must match it.
EXCERPT_CHARS = 1500
SEPARATOR = "\n…\n"
NOT_FOUND = "I couldn't find that in the file."

KINDS = [
    "electricity bill", "mobile phone bill", "shop invoice", "flight e-ticket", "train ticket", "bus ticket",
    "hotel booking confirmation", "rental agreement", "job offer letter", "salary slip", "resume of a software engineer",
    "resume of a nurse", "team meeting notes", "project status report", "school class timetable", "exam hall ticket",
    "college fee receipt", "doctor's prescription", "blood test lab report", "health insurance policy summary",
    "bank account statement", "home loan sanction letter", "product warranty card", "washing machine user manual section",
    "chapter of a study guide on networking", "research paper abstract and introduction", "recipe with steps",
    "travel itinerary for a family trip", "wedding invitation", "non-disclosure agreement", "purchase order",
    "income tax payment receipt", "gym membership terms", "car service record", "personal to-do and notes",
    "apartment society circular", "internship completion certificate", "online course syllabus", "event schedule",
    "restaurant menu with prices", "university admission letter", "leave application and approval", "policy handbook section",
]
SETTINGS = ["Bengaluru", "Chennai", "Mumbai", "Delhi", "Hyderabad", "Kochi", "Pune", "Kolkata", "Coimbatore", "Jaipur",
            "London", "Singapore", "Dubai", "Toronto", "Berlin"]

DOCUMENT_SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "file_name": {"type": "STRING"},
        "pages": {"type": "ARRAY", "items": {"type": "STRING"}},
    },
    "required": ["file_name", "pages"],
}
QA_SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "items": {
            "type": "ARRAY",
            "items": {
                "type": "OBJECT",
                "properties": {
                    "question": {"type": "STRING"},
                    "answer": {"type": "STRING"},
                    "pages": {"type": "ARRAY", "items": {"type": "INTEGER"}},
                    "type": {"type": "STRING"},
                    "answerable": {"type": "BOOLEAN"},
                },
                "required": ["question", "answer", "pages", "type", "answerable"],
            },
        },
    },
    "required": ["items"],
}
VERIFY_SCHEMA = {
    "type": "OBJECT",
    "properties": {"verdicts": {"type": "ARRAY", "items": {"type": "BOOLEAN"}}},
    "required": ["verdicts"],
}


class Teacher:
    """A small Gemini REST client: JSON-schema output, retries with backoff, a requests-per-minute limit."""

    def __init__(self, model, rpm):
        self.key = os.environ.get("GEMINI_API_KEY", "").strip()
        if not self.key:
            sys.exit("Set GEMINI_API_KEY first (PowerShell: $env:GEMINI_API_KEY = \"...\"). It is never saved.")
        self.model, self.gap, self.last = model, 60.0 / max(rpm, 1), 0.0
        self.tokens = {"prompt": 0, "output": 0, "calls": 0}

    def request(self, method, path, body=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(f"{API}/{path}", data=data, method=method,
                                     headers={"Content-Type": "application/json", "x-goog-api-key": self.key})
        with urllib.request.urlopen(req, timeout=180) as response:
            return json.loads(response.read())

    def json(self, prompt, schema, temperature):
        body = {
            "contents": [{"role": "user", "parts": [{"text": prompt}]}],
            "generationConfig": {"temperature": temperature, "responseMimeType": "application/json", "responseSchema": schema},
        }
        for attempt in range(8):
            wait = self.gap - (time.monotonic() - self.last)
            if wait > 0:
                time.sleep(wait)
            self.last = time.monotonic()
            try:
                result = self.request("POST", f"models/{self.model}:generateContent", body)
                usage = result.get("usageMetadata", {})
                self.tokens["prompt"] += usage.get("promptTokenCount", 0)
                self.tokens["output"] += usage.get("candidatesTokenCount", 0)
                self.tokens["calls"] += 1
                text = result["candidates"][0]["content"]["parts"][0]["text"]
                return json.loads(text)
            except urllib.error.HTTPError as error:
                if error.code in (429, 500, 502, 503, 504):
                    delay = min(300, 10 * 2 ** attempt)
                    print(f"  teacher busy ({error.code}); retrying in {delay}s", flush=True)
                    time.sleep(delay)
                    continue
                detail = error.read().decode(errors="replace")[:400]
                sys.exit(f"Gemini refused the request ({error.code}): {detail}")
            except (KeyError, IndexError, json.JSONDecodeError, urllib.error.URLError, TimeoutError) as error:
                print(f"  unusable teacher output ({type(error).__name__}); retrying", flush=True)
                time.sleep(5)
        return None


def read_jsonl(path):
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def append_jsonl(path, row):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as handle:
        handle.write(json.dumps(row, ensure_ascii=False) + "\n")


def make_documents(teacher, count):
    done = read_jsonl(DOCUMENTS)
    rng = random.Random(f"documents:{len(done)}")
    print(f"{len(done)} documents already written; writing {max(0, count - len(done))} more", flush=True)
    for index in range(len(done), count):
        kind, place = KINDS[index % len(KINDS)], rng.choice(SETTINGS)
        pages = rng.choice([1, 1, 2, 2, 3, 4])
        prompt = (
            f"Write the full text of a realistic {kind} as it would appear when the PDF's text is extracted on a phone. "
            f"Setting: {place}. Use {pages} page(s), each 500 to 1300 characters, with line breaks like the real document. "
            "Include many specific, consistent details: full names, organisations, reference numbers, dates, times, "
            "amounts with currency, addresses, conditions, steps or reasons, so many different questions can be asked. "
            "Invent everything; never use real people's personal data. Plain text only, no markdown. "
            "Also give a realistic file_name with extension, like a phone download (e.g. 'Invoice_Nov2026.pdf')."
        )
        document = teacher.json(prompt, DOCUMENT_SCHEMA, temperature=1.0)
        if not document or not document.get("pages"):
            continue
        pages_text = [p.strip() for p in document["pages"] if p.strip()][:5]
        doc_id = "D" + hashlib.sha256(f"{index}:{document['file_name']}".encode()).hexdigest()[:10]
        append_jsonl(DOCUMENTS, {"id": doc_id, "kind": kind, "file_name": document["file_name"][:80], "pages": pages_text})
        print(f"  [{index + 1}/{count}] {kind}: {document['file_name'][:60]}", flush=True)


def labelled(document):
    return "\n\n".join(f"[page {n}] {text}" for n, text in enumerate(document["pages"], 1))


def make_questions(teacher, verify):
    answered = {row["document"] for row in read_jsonl(QA)}
    documents = [d for d in read_jsonl(DOCUMENTS) if d["id"] not in answered]
    print(f"{len(answered)} documents already have questions; {len(documents)} to go", flush=True)
    for number, document in enumerate(documents, 1):
        prompt = (
            "You are writing training data for Fily, a small on-device voice assistant inside a file app. The user has this "
            f"document open:\n\n{labelled(document)}\n\n"
            "Write 12 questions a person would SAY about this open document, and Fily's ideal answer to each. Mix:\n"
            "- 4 'who/what/which' factual questions\n- 2 'why' or 'how' questions answered from the text\n"
            "- 1 yes/no question\n- 1 comparison or simple calculation from numbers in the text (show the result)\n"
            "- 1 'explain simply' question about one part\n- 1 question combining two details\n"
            "- 2 questions the document does NOT answer (plausible but absent)\n"
            "Questions: casual spoken English, some lowercase, some starting 'hey fily', a few with Indian English phrasing, "
            "refer to the document as 'this', 'it' or 'the file'. Do not ask for dates, amounts, email or phone alone; "
            "the app answers those itself.\n"
            "Answers: at most 2 short sentences, plain spoken English, no markdown or lists, only facts stated in the document, "
            f"end with the page like '(page 2).' when the facts come from one page. For unanswerable questions the answer must be "
            f"exactly: {NOT_FOUND}\n"
            "For each item give: question, answer, pages (supporting page numbers; empty if unanswerable), type "
            "(factual, why_how, yes_no, compare, explain, combine, unanswerable), answerable."
        )
        result = teacher.json(prompt, QA_SCHEMA, temperature=0.8)
        items = (result or {}).get("items", [])
        if not items:
            continue
        if verify:
            listing = "\n".join(f"{i}. Q: {it['question']}\n   A: {it['answer']}" for i, it in enumerate(items))
            check = teacher.json(
                f"Document:\n\n{labelled(document)}\n\nFor each numbered question and answer below, reply true only if the answer "
                f"is fully supported by the document, actually answers the question, and is short and spoken-friendly; an answer of "
                f"'{NOT_FOUND}' is correct only if the document truly lacks the answer.\n\n{listing}\n\n"
                f"Return verdicts: an array of {len(items)} booleans in order.",
                VERIFY_SCHEMA, temperature=0.0,
            )
            verdicts = (check or {}).get("verdicts", [])
            items = [it for i, it in enumerate(items) if i < len(verdicts) and verdicts[i]]
        for item in items:
            append_jsonl(QA, {"document": document["id"], **item})
        print(f"  [{number}/{len(documents)}] {document['file_name'][:50]}: kept {len(items)}", flush=True)


# ---- Building rows: the excerpt must look like what the app retrieves from the question alone ----

STOP = set("""the and for are was were what which who whom when where why how does did this that these those there with from
about into say says said tell show find give please file document doc page pages text can you your mine any all much many
have has had its they them hey fily okay is it my me of to in on at be do an a will would should explain""".split())


def words(text):
    return re.findall(r"[\w]+", text.lower())


def stem(word):
    for suffix, keep in (("ing", 5), ("ies", 4), ("es", 4), ("s", 3), ("ed", 4)):
        if len(word) > keep and word.endswith(suffix) and not word.endswith("ss"):
            return word[: -len(suffix)] + ("y" if suffix == "ies" else "")
    return word


def chunks(document, size=280):
    out = []
    for page, text in enumerate(document["pages"], 1):
        current = ""
        for piece in [p.strip() for p in re.split(r"\n+", text) if p.strip()]:
            if current and len(current) + len(piece) + 1 > size:
                out.append((page, current))
                current = ""
            current = f"{current} {piece}".strip()
        if current:
            out.append((page, current))
    return out


def excerpt_for(document, question):
    """BM25-style passage choice from the question, as the app's Passages.select does, within EXCERPT_CHARS."""
    parts = chunks(document)
    whole = SEPARATOR.join(f"[page {p}] {t}" for p, t in parts)
    if len(whole) <= EXCERPT_CHARS:
        return whole, False
    terms = {stem(w) for w in words(question) if len(w) >= 3 and w not in STOP}
    bags = [[stem(w) for w in words(t)] for _, t in parts]
    df = {t: sum(t in bag for bag in bags) for t in terms}
    scores = [sum(math.log(1 + len(parts) / df[t]) * bag.count(t) / (bag.count(t) + 1.2) for t in terms if df[t] and t in bag)
              for bag in bags]
    order = sorted(range(len(parts)), key=lambda i: -scores[i]) if any(scores) else list(range(len(parts)))
    chosen, used = [], 0
    for i in order:
        cost = len(f"[page {parts[i][0]}] {parts[i][1]}") + (len(SEPARATOR) if chosen else 0)
        if used + cost <= EXCERPT_CHARS:
            chosen.append(i)
            used += cost
    if 0 not in chosen and used + len(parts[0][1]) + 20 <= EXCERPT_CHARS:
        chosen.append(0)
    return SEPARATOR.join(f"[page {parts[i][0]}] {parts[i][1]}" for i in sorted(chosen)), True


def supported(answer, excerpt):
    """The app's Grounding check, approximately: numbers must appear, and half the key words."""
    if answer == NOT_FOUND:
        return True
    body = re.sub(r"\(pages? [\d, and-]+\)\.?", "", answer)
    numbers = {n.replace(",", "") for n in re.findall(r"\d+(?:[.,:/-]\d+)*", body)}
    if not numbers <= {n.replace(",", "") for n in re.findall(r"\d+(?:[.,:/-]\d+)*", excerpt)}:
        return False
    keys = {w[:6] for w in words(body) if len(w) >= 4 and not w.isdigit() and w not in STOP}
    known = {w[:6] for w in words(excerpt)}
    return len(keys) < 2 or len(keys & known) / len(keys) >= 0.5


def build(replay, seed):
    sys.path.insert(0, str(ROOT))
    from build_dataset import conversation, tool, reply
    from catalog import system
    from validate_dataset import validate_row
    documents = {d["id"]: d for d in read_jsonl(DOCUMENTS)}
    qa = read_jsonl(QA)
    rows = {"train": [], "validation": [], "test": []}
    dropped = 0
    for index, item in enumerate(qa):
        document = documents.get(item["document"])
        if not document:
            continue
        bucket = int(hashlib.sha256(document["id"].encode()).hexdigest(), 16) % 20
        split = "test" if bucket == 0 else "validation" if bucket == 1 else "train"
        excerpt, truncated = excerpt_for(document, item["question"])
        answer = item["answer"].strip()
        answerable = item["answerable"] and answer != NOT_FOUND
        # When the app's retrieval would not have shown the answer, the honest reply is "not found".
        if answerable and not supported(answer, excerpt):
            dropped += 1
            continue
        doc = "doc_1"
        turns = [
            ("user", item["question"].strip()),
            ("assistant", tool("getDocumentExcerpt", documentId=doc, maxChars=EXCERPT_CHARS)),
            ("tool", {"documentId": doc, "text": excerpt, "available": True, "truncated": truncated}),
            ("assistant", reply(answer if answerable else NOT_FOUND, [doc] if answerable else [])),
        ]
        row = conversation("distill_" + item.get("type", "factual"), split, index, turns,
                           {"selectedDocumentId": doc, "authorizedIds": [doc]}, ["distilled", "open_file_question"])
        row["source"] = "gemini_distilled_v1"
        validate_row(row)
        rows[split].append(row)
    rng = random.Random(seed)
    previous = ROOT / "data" / "train.jsonl"
    if replay and previous.exists():
        old = read_jsonl(previous)
        for row in rng.sample(old, min(replay, len(old))):
            row["messages"][0]["content"] = system(row["tools"])
            rows["train"].append(row)
    manifest = {"documents": len(documents), "qa": len(qa), "dropped_unsupported": dropped, "splits": {}}
    for split, items in rows.items():
        rng.shuffle(items)
        path = OUT / f"{split}.jsonl"
        path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in items), encoding="utf-8")
        manifest["splits"][split] = {"rows": len(items), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(manifest, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("stage", choices=["models", "documents", "questions", "build", "all"])
    parser.add_argument("--teacher", default=os.environ.get("FILY_TEACHER_MODEL", "gemini-3.5-flash-lite"),
                        help="Gemini model id; run the 'models' stage to see yours")
    parser.add_argument("--count", type=int, default=300, help="documents to write in total")
    parser.add_argument("--rpm", type=int, default=10, help="requests per minute (free tier is about 10)")
    parser.add_argument("--no-verify", action="store_true", help="skip the teacher's second check of its answers")
    parser.add_argument("--replay", type=int, default=400, help="old training rows mixed in so Fily keeps its other skills")
    parser.add_argument("--seed", type=int, default=8122026)
    args = parser.parse_args()
    if args.stage == "build":
        return build(args.replay, args.seed)
    teacher = Teacher(args.teacher, args.rpm)
    if args.stage == "models":
        for model in teacher.request("GET", "models?pageSize=200").get("models", []):
            if "generateContent" in model.get("supportedGenerationMethods", []):
                print(model["name"].removeprefix("models/"))
        return
    if args.stage in ("documents", "all"):
        make_documents(teacher, args.count)
    if args.stage in ("questions", "all"):
        make_questions(teacher, verify=not args.no_verify)
    if args.stage == "all":
        build(args.replay, args.seed)
    print(f"Teacher usage: {teacher.tokens}", flush=True)


if __name__ == "__main__":
    main()
