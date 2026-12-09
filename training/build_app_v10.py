"""App-exact curriculum v10: app v9's requests, now with the screen context the app sends, plus the
requests that need it.

The app reports what is on screen in APP_STATE (FilyPrompt.appState): in the library the section shown
("slides") and the top files listed, by ID and name; in the reader the open file's name. Every v9 family is
rebuilt with that context (listed names never overlap the request, so the v9 target stays right), and new
families act on it:
  listed_open / listed_act    "open the budget deck", "share the second one": the listed ID, no search
  listed_read                 "what's in the budget deck": read that file (getDocumentExcerpt), then answer
  listed_this                 "what is in this text file" with no file open: the one listed text file, else ask
  section_latest              "open the latest one" in Slides: the newest presentation
  reader_name                 "which file is this": the open file's name (the app reads the file first)
Rows the app answers by reading the open file first are written in that shape: the app's excerpt step is
context ("train": false) and only the answer is a target.
"""
import json
import random
import re
import sys
from collections import Counter
from pathlib import Path

import app_prompt as app
import build_app_v9 as v9
from build_app_v9 import clarify, listing, normal, reply, spoken, tool
from validate_dataset import validate_row

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "data" / "app_v10"
SEED = 10122026
EXCERPT_CHARS = 1500  # FilySession.EXCERPT_CHARS

SECTION_FILES = {
    "pdf": ["Invoice-4821-Nimbus.pdf", "Bank_Statement_Oct.pdf", "Rental_Agreement_2026.pdf", "Train_Ticket_PNR4421.pdf",
            "Degree_Certificate.pdf", "Q3_Report.pdf", "Service_Invoice_Kochi.pdf", "Lab_Report_Dec.pdf", "Insurance_Policy.pdf"],
    "slides": ["13790.pptx", "Budget_Deck_2026.pptx", "pH_Calculator_Project.pptx", "Team_Offsite.pptx", "Marketing_Plan_Q1.pptx",
               "Thesis_Defense.pptx", "Sales_Review.odp", "Product_Launch.pptx"],
    "sheets": ["Expenses_2026.xlsx", "Budget.xlsx", "Attendance_Nov.xlsx", "Inventory.csv", "Marks_Sem5.xlsx", "Sales_Q3.ods"],
    "docs": ["Cover_Letter.docx", "Project_Proposal.docx", "Meeting_Minutes.docx", "Lease_Draft.odt", "Essay_Final.docx"],
    "text": ["notes.txt", "todo.md", "shopping_list.txt", "README.md", "ideas.txt", "log_2026.txt"],
    "images": ["IMG_20261203_101522.jpg", "beach.png", "PXL_20261118.jpg", "Screenshot_2026-12-01.png", "receipt_photo.jpg"],
    "books": ["Atomic_Habits.epub", "The_Alchemist.epub", "Clean_Code.epub"],
    "media": ["voice_note_12.m4a", "birthday_video.mp4", "lecture_03.mp3"],
    "code": ["main.kt", "app.py", "index.js", "Calculator.java"],
}
ALL_FILES = [name for names in SECTION_FILES.values() for name in names]
SECTION_TYPE = {"pdf": "pdf", "slides": "presentation", "sheets": "spreadsheet", "docs": "word", "text": "text", "images": "image"}
SECTION_WORDS = {"pdf": "pdf", "slides": "presentation", "sheets": "spreadsheet", "docs": "document", "text": "text file", "images": "photo"}
TYPE_WORDS = {"text file": (".txt", ".md"), "presentation": (".pptx", ".odp"), "spreadsheet": (".xlsx", ".csv", ".ods"),
              "pdf": (".pdf",), "Word file": (".docx", ".odt"), "photo": (".jpg", ".png")}
VIEWER_FILES = {"pdf": SECTION_FILES["pdf"], "text": SECTION_FILES["text"] + SECTION_FILES["docs"] + SECTION_FILES["code"],
                "sheet": SECTION_FILES["sheets"], "sheets": SECTION_FILES["sheets"], "photo": SECTION_FILES["images"],
                "media": SECTION_FILES["media"]}

# What a listed file says (the excerpt ToolExecutor returns) and a grounded answer about it.
DOCS = {
    "13790.pptx": ("[page 1] pH Calculator. Register number, instructor and semester to be filled in before presenting.\n[page 2] The pH scale runs from 0 to 14, colour-coded from red (acidic) to purple (basic).\n[page 3] Enter the hydrogen ion concentration and the calculator gives the pH.",
                   "It's a presentation on a pH calculator: the colour-coded pH scale from 0 to 14 and working out pH from the hydrogen ion concentration."),
    "pH_Calculator_Project.pptx": ("[page 1] pH Calculator Project, Chemistry Lab, Semester 3.\n[page 2] Acids are below 7, bases above 7, and 7 is neutral.\n[page 3] Demo: lemon juice reads 2.4 and soap reads 9.8.",
                                   "It's a chemistry project deck: acids below 7, bases above 7, and a demo where lemon juice reads 2.4 and soap 9.8."),
    "Budget_Deck_2026.pptx": ("[page 1] Budget 2026.\n[page 2] Total budget INR 48 lakh, up 12% on 2025.\n[page 3] Biggest items: salaries, cloud hosting and travel.",
                              "It's the 2026 budget deck: INR 48 lakh in total, up 12% on 2025, mostly salaries, cloud hosting and travel."),
    "Team_Offsite.pptx": ("[page 1] Team Offsite, Coorg, 16-18 January.\n[page 2] Day 1 planning, day 2 trek, day 3 retrospective.\n[page 3] Bus leaves the office at 6 am.",
                          "It's the plan for the team offsite in Coorg on 16-18 January: planning, a trek and a retrospective, with the bus leaving at 6 am."),
    "Marketing_Plan_Q1.pptx": ("[page 1] Marketing Plan Q1.\n[page 2] Goal: 20,000 new sign-ups.\n[page 3] Channels: Instagram, college fests and referral offers.",
                               "It's the Q1 marketing plan: a goal of 20,000 new sign-ups through Instagram, college fests and referral offers."),
    "Thesis_Defense.pptx": ("[page 1] Thesis defence: Crop disease detection with small CNNs.\n[page 2] Dataset of 12,000 leaf images.\n[page 3] Accuracy 94% on the test set.",
                            "It's a thesis defence on detecting crop disease with small CNNs, using 12,000 leaf images and reaching 94% accuracy."),
    "Expenses_2026.xlsx": ("[Sheet1] Month, Rent, Food, Travel\nJanuary, 18000, 9200, 2400\nFebruary, 18000, 8700, 3100\nTotal, 36000, 17900, 5500",
                           "It's a 2026 expense sheet with rent, food and travel by month; rent is 18000 each month."),
    "Budget.xlsx": ("[Summary] Category, Planned, Spent\nGroceries, 12000, 11450\nUtilities, 4000, 4310\nSavings, 15000, 15000",
                    "It's a budget sheet comparing planned and spent amounts for groceries, utilities and savings."),
    "notes.txt": ("Call the bank about the card. Pick up the laptop from service on Saturday. Ask Priya for the project report.",
                  "It's a short to-do note: call the bank about the card, pick up the laptop on Saturday and ask Priya for the project report."),
    "todo.md": ("# To do\n- Renew passport\n- Pay electricity bill\n- Book dentist appointment",
                "It's a to-do list: renew the passport, pay the electricity bill and book a dentist appointment."),
    "shopping_list.txt": ("Milk, eggs, bread, rice, tomatoes, onions, dish soap.", "It's a shopping list: milk, eggs, bread, rice, tomatoes, onions and dish soap."),
    "Meeting_Minutes.docx": ("Meeting minutes, 2 December. Attendees: Arjun, Meera, Lena. Decided to move the launch to 15 January. Lena will send the budget by Friday.",
                             "They're the minutes of the 2 December meeting: the launch moved to 15 January and Lena will send the budget by Friday."),
    "Project_Proposal.docx": ("Proposal: a library app for the college. Cost estimate INR 2.4 lakh. Timeline 10 weeks.",
                              "It's a proposal for a college library app, estimated at INR 2.4 lakh over 10 weeks."),
    "Service_Invoice_Kochi.pdf": ("[page 1] Popular Motors, Kochi. Service invoice for KL-07 car.\n[page 2] Labour 457.00. Teflon coating. Total 4825.09.",
                                  "It's a car service invoice from Popular Motors in Kochi, with a total of 4825.09."),
    "Q3_Report.pdf": ("[page 1] Q3 Report. Revenue INR 3.2 crore, up 8%.\n[page 2] New customers: 140.", "It's the Q3 report: revenue of INR 3.2 crore, up 8%, and 140 new customers."),
}
NO_TEXT = "This file has no readable text, so I can't answer that."


def words(text):
    return {w for w in re.findall(r"[a-z0-9]+", text.lower()) if len(w) >= 3}


def name_words(name):
    return words(spoken(name))


class Builder(v9.Builder):
    """v9's families, each rendered with the screen context the app now sends."""

    def __init__(self, split, held_out):
        super().__init__(split, held_out)
        self.rng = random.Random(f"{SEED}:{split}")

    def context(self, request, open_id, viewer, turns, selected, section, listed, open_name):
        rng = self.rng
        said = words(request)
        if open_id:
            if open_name is None:
                pool = [n for n in VIEWER_FILES.get(viewer or "pdf", SECTION_FILES["pdf"]) if not (name_words(n) & said)]
                open_name = rng.choice(pool) if pool else None
            return None, (), open_name
        if section is None:
            section = rng.choice(["all"] * 6 + list(SECTION_FILES))
        if listed is None:
            pool = [n for n in (ALL_FILES if section == "all" else SECTION_FILES[section]) if not (name_words(n) & said)]
            names = rng.sample(pool, min(len(pool), rng.choice([0, 2, 3, 4, 5, 5, 5])))
            used = set(re.findall(r"doc_\d+", json.dumps(turns))) | set(selected)
            free = [f"doc_{i}" for i in range(1, 40) if f"doc_{i}" not in used]
            start = rng.randrange(0, 12)
            listed = list(zip(free[start:start + len(names)], names))
        return section, listed, None

    def add(self, family, request, after, route="Library", open_id=None, viewer=None, page=None, page_count=None,
            sheet=None, selected=(), history=(), content=None, wrap=True, section=None, listed=None, open_name=None, app_read=None):
        """app_read: the excerpt text the app read itself before asking (readsOpenFile); None when the model starts."""
        raw = request
        request = self.say(request) if wrap else request
        if normal(request) in self.held_out or normal(raw) in self.held_out:
            self.dropped["held_out:" + family] += 1
            return
        capabilities = app.VIEWERS[viewer] if viewer else []
        tools = app.select(request, open_id, capabilities)
        turns = after if isinstance(after, list) else [("assistant", after)]
        for role, value in turns:
            if role == "assistant" and value["kind"] == "tool" and value["name"] not in tools:
                self.dropped["not_offered:" + family + ":" + value["name"]] += 1
                return
        reads = app.reads_open_file(request, open_id)
        if reads != (app_read is not None):
            self.dropped[("app_reads_file:" if reads else "app_does_not_read:") + family] += 1
            return
        if reads:
            if "getDocumentExcerpt" not in tools:
                self.dropped["app_read_not_offered:" + family] += 1
                return
            excerpt = {"documentId": open_id, "text": app_read, "available": bool(app_read), "truncated": False}
            turns = [("context", tool("getDocumentExcerpt", documentId=open_id, maxChars=EXCERPT_CHARS)), ("tool", excerpt)] + turns
        rng = self.rng
        content = rng.random() > 0.1 if content is None else content
        reads_content = any(role in ("assistant", "context") and value["kind"] == "tool" and value["name"] in ("getDocumentExcerpt", "findTextInDocument")
                            for role, value in turns)
        if reads or reads_content:
            content = True
        last = rng.choice([None, None, None, ("openDocument", "opened"), ("searchLibrary", "done"), ("next_page", "done")])
        if route != "Library" and not open_id:
            section, listed = None, []
        else:
            section, listed, open_name = self.context(request, open_id, viewer, turns, selected, section, listed, open_name)
        state = app.app_state(rng.choice(v9.TODAYS), route, open_id=open_id, page=page, page_count=page_count,
                              capabilities=capabilities, sheet=sheet, selected=selected, last_action=last, content=content,
                              open_name=open_name, section=section, listed=listed or ())
        messages = [{"role": "system", "content": app.system(tools)}, {"role": "user", "content": "APP_STATE=" + app.dumps(state)}]
        for role, value in history:
            messages.append({"role": role, "content": value, **({"train": False} if role == "assistant" else {})})
        for role, value in [("user", request)] + turns:
            text = value if isinstance(value, str) else app.dumps(value)
            if role == "context":
                messages.append({"role": "assistant", "content": text, "train": False})
            else:
                messages.append({"role": role, "content": text})
        index = self.counts[family]
        self.counts[family] += 1
        row = {"id": f"{self.split}:app_v10_{family}:{index}", "family": f"app_v10_{family}", "variant_group": f"{self.split}:{family}:{index}",
               "split": self.split, "tags": ["app_exact", "screen_context"], "source": "synthetic_app_v10", "tools": tools, "state": state,
               "messages": messages}
        checked = [{k: v for k, v in m.items() if k != "train"} for m in messages[:2] + messages[2 + len(history):]]
        validate_row({**row, "messages": checked})
        self.rows.append(row)

    # ---------- New: what is on screen ----------

    def listed_files(self, rng, section=None, count=None, must=()):
        if must and section is None:
            # A listed file is in the section shown: its own section, or All.
            own = next(s for s, names in SECTION_FILES.items() if must[0] in names)
            section = rng.choice(["all", own])
        section = section or rng.choice(["all", "all"] + list(SECTION_FILES))
        pool = [n for n in (ALL_FILES if section == "all" else SECTION_FILES[section]) if n not in must]
        names = list(must) + rng.sample(pool, min(len(pool), (count or rng.randrange(3, 6)) - len(must)))
        rng.shuffle(names)
        start = rng.randrange(1, 9)
        return section, [(f"doc_{start + i}", n) for i, n in enumerate(names)]

    def said_name(self, rng, name):
        """How someone says a listed file's name: its words, sometimes only the telling ones."""
        stem = spoken(name)
        parts = [w for w in stem.split() if not w.isdigit() or len(w) > 3]
        if len(parts) > 2 and rng.random() < 0.5:
            parts = parts[:2]
        return " ".join(parts) or stem

    def on_screen(self, n):
        rng = self.rng
        ordinals = ["first", "second", "third", "fourth", "fifth"]
        named_with_doc = [n for n in ALL_FILES if len(name_words(n)) >= 1 and not spoken(n).isdigit()]
        for _ in range(n):
            # Open a listed file by its name: no search, the ID is on screen.
            target = rng.choice(named_with_doc)
            section, listed = self.listed_files(rng, must=[target])
            if sum(1 for _, other in listed if name_words(other) & name_words(target)) > 1:
                continue
            doc = next(i for i, name in listed if name == target)
            phrase = rng.choice(["open {}", "open the {}", "show me the {}", "open {} please", "view the {}", "open up {}"])
            self.add("listed_open", phrase.format(self.said_name(rng, target)), tool("openDocument", documentId=doc),
                     section=section, listed=listed)
        for _ in range(n):
            # Share or print a listed file, by name or by its place in the list.
            section, listed = self.listed_files(rng)
            index = rng.randrange(len(listed))
            doc, name = listed[index]
            verb, name_tool = rng.choice([("share", "prepareShareDocument"), ("send", "prepareShareDocument"), ("print", "preparePrintDocument")])
            if rng.random() < 0.5 and index < 5:
                said = rng.choice([f"{verb} the {ordinals[index]} one", f"{verb} the {ordinals[index]} file", f"{verb} the {ordinals[index]} item"])
            else:
                if sum(1 for _, other in listed if name_words(other) & name_words(name)) > 1:
                    continue
                said = f"{verb} the {self.said_name(rng, name)}"
            self.add("listed_act", said, tool(name_tool, documentId=doc), section=section, listed=listed)
        for _ in range(n // 3):
            section, listed = self.listed_files(rng, count=rng.randrange(3, 6))
            ids = [doc for doc, _ in listed[:2]]
            self.add("listed_act_two", rng.choice(["share the first two", "send the first two files", "share the top two"]),
                     tool("prepareShareDocuments", documentIds=ids), section=section, listed=listed)

    def listed_read(self, n):
        rng = self.rng
        ordinals = ["first", "second", "third", "fourth", "fifth"]
        readable = list(DOCS)
        for _ in range(n):
            target = rng.choice(readable + SECTION_FILES["images"][:2])
            section, listed = self.listed_files(rng, must=[target])
            if sum(1 for _, other in listed if name_words(other) & name_words(target)) > 1 and not spoken(target).isdigit():
                continue
            doc = next(i for i, name in listed if name == target)
            index = next(i for i, (d, _) in enumerate(listed) if d == doc)
            if spoken(target).isdigit() or rng.random() < 0.4:
                said = rng.choice([f"what's in the {ordinals[index]} one", f"what is the {ordinals[index]} file about",
                                   f"tell me what the {ordinals[index]} file says", f"what does the {ordinals[index]} one say"])
            else:
                said = rng.choice(["what's in the {}", "what is the {} about", "what does the {} say", "tell me about the {}",
                                   "summarize the {}", "describe the {}"]).format(self.said_name(rng, target))
            text, answer = DOCS.get(target, ("", NO_TEXT))
            result = {"documentId": doc, "text": text, "available": bool(text), "truncated": False}
            final = reply(answer, [doc] if text else [])
            self.add("listed_read", said, [("assistant", tool("getDocumentExcerpt", documentId=doc, maxChars=EXCERPT_CHARS)),
                                           ("tool", app.dumps(result)), ("assistant", final)], section=section, listed=listed)

    def listed_this(self, n):
        """"this text file" with no file open: the one listed file of that kind, else ask which."""
        rng = self.rng
        for _ in range(n):
            kind, endings = rng.choice(list(TYPE_WORDS.items()))
            said = rng.choice(["what is in this {}", "what's in this {}", "open this {}", "share this {}", "what does this {} say"]).format(kind)
            matching = [n for n in ALL_FILES if n.endswith(endings)]
            choice = rng.random()
            if choice < 0.5:
                target = rng.choice(matching)
                others = [n for n in ALL_FILES if not n.endswith(endings)]
                names = [target] + rng.sample(others, rng.randrange(1, 4))
                rng.shuffle(names)
                start = rng.randrange(1, 9)
                listed = [(f"doc_{start + i}", n) for i, n in enumerate(names)]
                doc = next(i for i, name in listed if name == target)
                if said.startswith("open"):
                    final = tool("openDocument", documentId=doc)
                elif said.startswith("share"):
                    final = tool("prepareShareDocument", documentId=doc)
                else:
                    text, answer = DOCS.get(target, ("", NO_TEXT))
                    result = {"documentId": doc, "text": text, "available": bool(text), "truncated": False}
                    final = [("assistant", tool("getDocumentExcerpt", documentId=doc, maxChars=EXCERPT_CHARS)), ("tool", app.dumps(result)),
                             ("assistant", reply(answer, [doc] if text else []))]
            elif choice < 0.8 and len(matching) >= 2:
                names = rng.sample(matching, 2) + rng.sample([n for n in ALL_FILES if not n.endswith(endings)], rng.randrange(0, 3))
                rng.shuffle(names)
                start = rng.randrange(1, 9)
                listed = [(f"doc_{start + i}", n) for i, n in enumerate(names)]
                both = [n for n in names if n.endswith(endings)]
                final = clarify(f"Which one: {listing(both, 'or')}?")
            else:
                names = rng.sample([n for n in ALL_FILES if not n.endswith(endings)], rng.randrange(0, 4))
                start = rng.randrange(1, 9)
                listed = [(f"doc_{start + i}", n) for i, n in enumerate(names)]
                final = clarify("Which file do you mean? Open it or tell me its name.")
            self.add("listed_this", said, final, section=rng.choice(["all", None]) or "all", listed=listed)

    def section_latest(self, n):
        rng = self.rng
        for _ in range(n):
            section = rng.choice(list(SECTION_TYPE))
            said = rng.choice(["open the latest one", "open the newest one", "show me the most recent one", "which is the latest one",
                               "open the latest {}", "find the newest {}"]).format(SECTION_WORDS[section])
            _, listed = self.listed_files(rng, section=section)
            self.add("section_latest", said, tool("searchLibrary", query="", fileType=SECTION_TYPE[section], sort="modified_desc"),
                     section=section, listed=listed)

    def reader_name(self, n):
        rng = self.rng
        for _ in range(n):
            viewer = rng.choice(["pdf", "pdf", "text", "sheets"])
            s = self.open_file(viewer)
            name = rng.choice([d for d in DOCS if d in VIEWER_FILES[viewer]] or VIEWER_FILES[viewer])
            text = DOCS.get(name, ("Page text.", ""))[0]
            said = rng.choice(["which file is this", "what file is this", "what's this file called", "what is the name of this file",
                               "which document am I looking at", "what's the name of this document"])
            self.add("reader_name", said, reply(f"This is {spoken(name)}.", [s["open_id"]]), open_name=name, app_read=text, **s)


def build(split, held_out):
    b = Builder(split, held_out)
    scale = 1 if split == "train" else 0.08
    k = lambda x: max(2, int(x * scale))
    b.library(k(220))
    b.creating(k(160))
    b.by_name(k(110))
    b.selection(k(120))
    b.talk(k(50))
    b.reader(k(170))
    b.follow_ups(k(70))
    b.on_screen(k(160))
    b.listed_read(k(180))
    b.listed_this(k(110))
    b.section_latest(k(80))
    b.reader_name(k(70))
    return b


def main():
    held_out = {normal(c["say"]) for c in json.loads(v9.PROBE.read_text(encoding="utf-8")) if len(c["say"].split()) >= 5}
    OUT.mkdir(parents=True, exist_ok=True)
    report = {"seed": SEED, "held_out_requests": len(held_out)}
    for split in ["train", "validation"]:
        b = build(split, held_out)
        rows = b.rows
        random.Random(f"{SEED}:{split}:shuffle").shuffle(rows)
        with (OUT / f"{split}.jsonl").open("w", encoding="utf-8", newline="\n") as f:
            for row in rows:
                f.write(json.dumps(row, ensure_ascii=False) + "\n")
        report[split] = {"rows": len(rows), "families": dict(sorted(Counter(r["family"] for r in rows).items())), "dropped": dict(b.dropped)}
    (OUT / "manifest.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({s: report[s]["rows"] for s in ["train", "validation"]}), json.dumps(report["train"]["dropped"]))
    print(json.dumps(report["train"]["families"]))


if __name__ == "__main__":
    sys.exit(main())
