"""Phone probe: everyday requests, sent to a GGUF model exactly as the app sends them.

Each case in probe_commands.json is rendered with app_prompt.py (the app's policy, offered tools,
APP_STATE and grammar) and answered by llama-server at temperature 0. A case may add "then": the
search step and its tool result, to test the step after it. Cases marked "app" are normally answered
by QuickCommands before the model; they are scored but reported apart.

  python probe_phone.py --server path/to/llama-server old.gguf new.gguf
"""
import argparse
import json
import socket
import subprocess
import time
import urllib.request
from pathlib import Path

import app_prompt as app

ROOT = Path(__file__).resolve().parent
TODAY = "2026-12-09"


OPEN_NAMES = {"pdf": "Rental_Agreement_2026.pdf", "text": "notes.txt", "sheet": "Budget.xlsx", "sheets": "Budget.xlsx",
              "photo": "IMG_20261203_101522.jpg", "media": "birthday_video.mp4"}
# What the library lists when a case doesn't say: files no probe request names.
LISTED = [["doc_6", "Lab_Report_Dec.pdf"], ["doc_7", "Expenses_2026.xlsx"], ["doc_8", "Team_Offsite.pptx"], ["doc_9", "beach.png"]]


def case_prompt(case):
    viewer = case.get("viewer")
    open_id = "doc_1" if viewer else None
    capabilities = app.VIEWERS[viewer] if viewer else []
    if app.STATE_KEYS and "openFileName" in app.STATE_KEYS:
        context = {"open_name": case.get("open_name", OPEN_NAMES[viewer])} if viewer else \
            {"section": case.get("section", "all"), "listed": [tuple(x) for x in case.get("listed", LISTED)]}
    else:
        context = {}
    state = app.app_state(TODAY, "Reader" if viewer else "Library", open_id=open_id,
                          page=3 if viewer == "pdf" else None, page_count=12 if viewer == "pdf" else None,
                          capabilities=capabilities, sheet="Sheet1" if viewer in ("sheet", "sheets") else None,
                          selected=case.get("selected", ()), **context)
    tools = app.select(case["say"], open_id, capabilities)
    turns = [("user", "APP_STATE=" + app.dumps(state)), ("user", case["say"])] + [tuple(t) for t in case.get("then", [])]
    return tools, app.render(app.system(tools), turns), app.grammar(tools)


def ok(output, want):
    try:
        out = json.loads(output)
    except ValueError:
        return False
    got = out.get("name") if out.get("kind") == "tool" else out.get("kind")
    if got not in want["any"]:
        return False
    if out.get("kind") != "tool":
        text = out.get("text", "").lower()
        return all(word.lower() in text for word in want.get("reply", []))
    args = out.get("arguments", {})
    for key, value in want.get("args", {}).items():
        have = args.get(key)
        if isinstance(value, list):
            if have != value:
                return False
        elif str(have).lower() != str(value).lower():
            return False
    # openDocument with a name for an ID works too: ToolExecutor.openByName searches the names.
    searched = " ".join(str(args.get(k, "")) for k in ("query", "category", "documentId")).lower()
    if "names" in want and not any(word in searched for word in want["names"]):
        return False
    if "text" in want and not any(word in str(args.get("text", "")).lower() for word in want["text"]):
        return False
    if "query" in want and not any(word in str(args.get("query", "")).lower() for word in want["query"]):
        return False
    if "ops" in want and args.get("operation") not in want["ops"]:
        return False
    return True


def serve(server, model):
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    process = subprocess.Popen([server, "-m", model, "--port", str(port), "-c", "4096", "-t", "8", "-ngl", "0", "--no-webui"],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(180):
        try:
            urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2)
            return process, port
        except Exception:
            time.sleep(1)
    process.terminate()
    raise SystemExit(f"llama-server did not start for {model}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--server", required=True)
    parser.add_argument("--cases", default=str(ROOT / "probe_commands.json"))
    parser.add_argument("--out", default="probe_report.json")
    parser.add_argument("models", nargs="+")
    args = parser.parse_args()
    cases = json.loads(Path(args.cases).read_text(encoding="utf-8"))
    report = {"cases": [], "scores": {}}
    outputs = {}
    for model in args.models:
        label = Path(model).name
        process, port = serve(args.server, model)
        try:
            for i, case in enumerate(cases):
                tools, prompt, grammar = case_prompt(case)
                body = {"prompt": prompt, "temperature": 0, "n_predict": 200, "stop": ["<|im_end|>"], "cache_prompt": False, "grammar": grammar}
                request = urllib.request.Request(f"http://127.0.0.1:{port}/completion", data=app.dumps(body).encode(),
                                                 headers={"Content-Type": "application/json"})
                outputs[(label, i)] = json.load(urllib.request.urlopen(request, timeout=600))["content"].strip()
        finally:
            process.terminate()
    labels = [Path(m).name for m in args.models]
    for i, case in enumerate(cases):
        tools, _, _ = case_prompt(case)
        row = {"say": case["say"], "viewer": case.get("viewer"), "app": bool(case.get("app")), "tools": tools, "results": {}}
        for label in labels:
            out = outputs[(label, i)]
            row["results"][label] = {"ok": ok(out, case["want"]), "output": out}
        report["cases"].append(row)
        marks = " ".join(f"{label[:14]}:{'OK ' if row['results'][label]['ok'] else 'BAD'}" for label in labels)
        print(f"{case['say'][:44]:44} {'[app]' if row['app'] else '     '} {marks} | {row['results'][labels[-1]]['output'][:110]}")
    for label in labels:
        model_cases = [c for c in report["cases"] if not c["app"]]
        report["scores"][label] = {"all": f"{sum(c['results'][label]['ok'] for c in report['cases'])}/{len(cases)}",
                                   "model_reached": f"{sum(c['results'][label]['ok'] for c in model_cases)}/{len(model_cases)}"}
    if len(labels) > 1:
        first, last = labels[0], labels[-1]
        report["lost_vs_first"] = [c["say"] for c in report["cases"] if c["results"][first]["ok"] and not c["results"][last]["ok"]]
    Path(args.out).write_text(json.dumps(report, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    print("SCORES", json.dumps(report["scores"]), "LOST", json.dumps(report.get("lost_vs_first", [])))


if __name__ == "__main__":
    main()
