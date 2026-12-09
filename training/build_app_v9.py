"""App-exact action curriculum (app v9): the first step the phone actually asks the model for.

Every row is rendered the way the app renders it (app_prompt.py reads the Kotlin sources): the policy,
the tools ToolSelector offers for that exact request, APP_STATE with capabilityFacts, screen, page and
the operations the open viewer really registers, and the tool-result JSON ToolExecutor writes.

Targets what the shipped model got wrong on the phone and what earlier data never covered:
  notes with content (createTextDocument), photos to PDF, scrolling, go_to_page with any page,
  bookmarking the page on screen, finding a word in the open file, PDF actions on the open file,
  merge/share/print by name (search first, then act on the listed IDs), selections in the library,
  and saying "I can't do that in this file" for operations the open viewer doesn't have.
Requests the app answers without the model (QuickCommands, the answer engine) may still appear:
the model must handle them the same way if the app ever passes them on.

The held-out phone probe (probe_commands.json) is never used here: its requests are excluded.
"""
import json
import random
import re
import sys
from collections import Counter
from pathlib import Path

import app_prompt as app
from validate_dataset import validate_row

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "data" / "app_v9"
SEED = 9122026
PROBE = ROOT / "probe_commands.json"

TODAYS = ["2026-11-20", "2026-12-02", "2026-12-09", "2027-01-15", "2027-02-03", "2027-03-21"]
WRAP = {
    "train": ["{}", "{}", "{}", "Hey Fily, {}", "Fily, {}", "Please {}", "Can you {}?", "Could you {}?", "Um, {}", "Okay, {}", "{} please", "{} now"],
    "validation": ["{}", "Fily, would you {}?", "So {}"],
}
NUMBER_WORDS = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"]

# Kinds of file the user names. Generic ones map to a ToolExecutor category (names only, query empty);
# specific ones are searched by their words.
GENERIC = {"resume": "resume", "CV": "resume", "biodata": "resume", "invoice": "invoice", "invoices": "invoice", "bills": "bill",
           "receipt": "receipt", "receipts": "receipt", "ticket": "ticket", "tickets": "ticket", "statement": "statement",
           "certificate": "certificate", "certificates": "certificate", "contract": "contract", "agreement": "agreement",
           "report": "report", "reports": "report"}
SPECIFIC = {"offer letter": "offer letter", "salary slip": "salary slip", "payslip": "payslip", "passport": "passport",
            "aadhaar card": "aadhaar", "PAN card": "pan card", "insurance policy": "insurance policy", "medical report": "medical report",
            "lab results": "lab results", "marksheet": "marksheet", "project proposal": "project proposal", "meeting notes": "meeting notes",
            "tax return": "tax return", "flight ticket": "flight ticket", "lease": "lease", "budget sheet": "budget", "thesis": "thesis",
            "user manual": "user manual", "physics notes": "physics notes", "Q3 report": "q3 report", "invoice from Nimbus Labs": "invoice nimbus labs",
            "Delta Forge contract": "delta forge contract", "Kavya's resume": "kavya resume", "loan agreement": "loan agreement",
            "fee receipt": "fee receipt", "hotel booking": "hotel booking", "warranty card": "warranty", "college ID": "college id",
            "driving licence": "driving licence", "home loan statement": "home loan statement", "exam timetable": "exam timetable",
            "notes": "notes", "Arjun's offer letter": "arjun offer letter", "GST invoice": "gst invoice", "rent receipt": "rent receipt"}
FILE_TYPES = {"pdf": "pdf", "PDF": "pdf", "photo": "image", "photos": "image", "picture": "image", "pictures": "image", "video": "video",
              "videos": "video", "spreadsheet": "spreadsheet", "Excel file": "spreadsheet", "Word document": "word", "presentation": "presentation",
              "song": "audio", "text file": "text", "file": None, "document": None}
FILE_NAMES = {
    "resume": ["Kavya_Rao_Resume.pdf", "Arjun-CV-2026.pdf", "resume_final.docx", "Meera_Iyer_CV.pdf"],
    "invoice": ["Invoice-4821-Nimbus.pdf", "invoice_7730.pdf", "Aster_invoice_1093.pdf", "Invoice_March.pdf"],
    "bill": ["Electricity_Bill_Nov.pdf", "water-bill-oct.pdf", "phone_bill.pdf"],
    "receipt": ["Receipt_Amazon_0912.pdf", "fee_receipt_sem5.pdf", "rent-receipt-nov.pdf"],
    "ticket": ["Train_Ticket_PNR4421.pdf", "flight-ticket-blr-del.pdf", "boarding_pass.pdf"],
    "statement": ["Bank_Statement_Oct.pdf", "HDFC_statement_Q3.pdf", "card-statement-nov.pdf"],
    "certificate": ["Degree_Certificate.pdf", "internship-certificate.pdf", "Course_Certificate_Python.pdf"],
    "contract": ["Delta_Forge_Contract.pdf", "services-contract-aster.pdf", "Signed_Contract.pdf"],
    "agreement": ["Rental_Agreement_2026.pdf", "Loan_Agreement.pdf", "NDA_agreement.pdf"],
    "report": ["Q3_Report.pdf", "Lab_Report_Dec.pdf", "project-report-final.docx"],
    "image": ["IMG_20261203_101522.jpg", "beach.png", "PXL_20261118.jpg"],
}
NOTES = [("Buy milk tomorrow", "Buy milk"), ("Call the plumber at 5 pm", "Call the plumber"), ("Pay the rent on the 1st", "Pay rent"),
         ("Submit the assignment by Friday", "Assignment"), ("Dentist appointment on Monday at 10 am", "Dentist appointment"),
         ("Pick up the dry cleaning", "Dry cleaning"), ("Renew the car insurance next week", "Car insurance"), ("Mom's birthday is on 14 March", "Mom's birthday"),
         ("Book train tickets to Chennai", "Train tickets"), ("Send the report to Arjun", "Send report"), ("Water the plants every morning", "Water plants"),
         ("Bring the charger to the office", "Charger"), ("Team lunch on Thursday at 1 pm", "Team lunch"), ("Order a new phone cover", "Phone cover"),
         ("Return the library books by the 20th", "Library books"), ("Ask Priya about the project budget", "Project budget"),
         ("Gym at 6 am tomorrow", "Gym"), ("Get vegetables, eggs and bread", "Groceries"), ("Recharge the metro card", "Metro card"),
         ("Meeting with the landlord on Saturday", "Landlord meeting")]
TITLES = ["shopping list", "ideas", "to do", "trip plan", "recipes", "workout plan", "packing list", "study plan"]
WORDS = ["refund", "deadline", "penalty", "warranty", "late fee", "termination", "Kotlin", "invoice number", "signature", "GST",
         "interest rate", "notice period", "due date", "total", "address", "confidential", "salary", "insurance"]
OFF_TOPIC = ["what's the weather today", "tell me a joke", "who won the cricket match yesterday", "write me a poem about rain",
             "what's the capital of France", "play some music on Spotify", "set an alarm for 6 am", "order food for me",
             "what's the latest news", "translate hello into French", "book me a cab"]
OFF_TOPIC_REPLY = "I focus on files and Xfiles. I can help find a document or explain an app feature."
CANT = "I can't do that in this file."
NO_PAGES = "This file has no pages. Say scroll down instead."


def tool(name, **arguments):
    return {"kind": "tool", "name": name, "arguments": arguments}


def reply(text, citations=()):
    return {"kind": "reply", "text": text, "citations": list(citations)}


def clarify(text):
    return {"kind": "clarify", "text": text}


def spoken(name):
    """FilyReplies.spoken."""
    stem = name.rsplit(".", 1)[0] if "." in name else name
    return re.sub(" +", " ", re.sub(r"[_\-]+", " ", stem)).strip() or name


def listing(names, joiner):
    names = [spoken(n) for n in names]
    return names[0] if len(names) == 1 else ", ".join(names[:-1]) + f" {joiner} " + names[-1]


def search_args(thing, sort="relevance"):
    """searchLibrary arguments for a named kind of file, the convention earlier data trained."""
    if thing in GENERIC:
        return {"query": "", "category": GENERIC[thing], "sort": sort}
    if thing in SPECIFIC:
        return {"query": SPECIFIC[thing], "sort": sort}
    file_type = FILE_TYPES[thing]
    return {"query": "", **({"fileType": file_type} if file_type else {}), "sort": sort}


def normal(text):
    return re.sub(r"[^a-z0-9 ]", "", text.lower()).strip()


class Builder:
    def __init__(self, split, held_out):
        self.split = split
        self.rng = random.Random(f"{SEED}:{split}")
        self.rows = []
        self.counts = Counter()
        self.dropped = Counter()
        self.held_out = held_out

    def say(self, text):
        rng = self.rng
        text = rng.choice(WRAP[self.split]).format(text)
        if rng.random() < 0.25:
            text = text.lower().rstrip("?.!")
        elif rng.random() < 0.6:
            text = text[0].upper() + text[1:]
        return text

    def add(self, family, request, after, route="Library", open_id=None, viewer=None, page=None, page_count=None,
            sheet=None, selected=(), history=(), content=None, wrap=True):
        """after: the assistant target, or a list of (role, value) turns starting with it."""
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
        if app.reads_open_file(request, open_id):
            # The app reads the file itself and asks the model only for the answer.
            self.dropped["app_reads_file:" + family] += 1
            return
        rng = self.rng
        content = rng.random() > 0.1 if content is None else content
        last = rng.choice([None, None, None, ("openDocument", "opened"), ("searchLibrary", "done"), ("next_page", "done")])
        state = app.app_state(rng.choice(TODAYS), route, open_id=open_id, page=page, page_count=page_count,
                              capabilities=capabilities, sheet=sheet, selected=selected, last_action=last, content=content)
        messages = [{"role": "system", "content": app.system(tools)}, {"role": "user", "content": "APP_STATE=" + app.dumps(state)}]
        for role, value in history:
            # What the app remembers; produced by the app or an earlier request, so not a training target here.
            messages.append({"role": role, "content": value, **({"train": False} if role == "assistant" else {})})
        for role, value in [("user", request)] + turns:
            messages.append({"role": role, "content": value if isinstance(value, str) else app.dumps(value)})
        index = self.counts[family]
        self.counts[family] += 1
        row = {"id": f"{self.split}:app_v9_{family}:{index}", "family": f"app_v9_{family}", "variant_group": f"{self.split}:{family}:{index}",
               "split": self.split, "tags": ["app_exact"], "source": "synthetic_app_v9", "tools": tools, "state": state, "messages": messages}
        validate_row({**row, "messages": messages[:2] + messages[2 + len(history):]})
        self.rows.append(row)

    # ---------- Library screen ----------

    def library(self, n):
        rng = self.rng
        things = list(GENERIC) + list(SPECIFIC)
        open_verbs = ["open {}", "open my {}", "open the {}", "open up my {}", "show me my {}", "show me the {}", "pull up my {}",
                      "bring up the {}", "view my {}", "I need my {}", "get me the {}", "launch the {}", "can I see my {}"]
        find_verbs = ["where is my {}", "find my {}", "find the {}", "search for my {}", "do I have any {}", "look for the {}",
                      "is there any {} somewhere", "I can't find my {}", "where did I keep the {}", "search my files for the {}"]
        for _ in range(n):
            thing = rng.choice(things)
            self.add("open_named", rng.choice(open_verbs).format(thing), tool("searchLibrary", **search_args(thing)), route=self.route())
            thing = rng.choice(things)
            self.add("find_named", rng.choice(find_verbs).format(thing), tool("searchLibrary", **search_args(thing)), route=self.route())
        latest = ["open my latest {}", "open the newest {}", "show me my latest {}", "show the newest {}", "which is my latest {}",
                  "find the latest {}", "open the {} I saved last", "my newest {}", "open the most recently modified {}"]
        biggest = ["show me the biggest {}", "which {} is the largest", "find my largest {}", "what are my biggest {}"]
        kinds = [k for k in list(GENERIC) + list(FILE_TYPES) + ["salary slip", "payslip", "offer letter", "medical report", "tax return"]]
        for _ in range(n // 2):
            thing = rng.choice(kinds)
            self.add("latest", rng.choice(latest).format(thing), tool("searchLibrary", **search_args(thing, "modified_desc")), route=self.route())
        for _ in range(n // 5):
            thing = rng.choice(["files", "pdfs", "videos", "photos", "documents"])
            file_type = {"files": None, "documents": None, "pdfs": "pdf", "videos": "video", "photos": "image"}[thing]
            args = {"query": "", **({"fileType": file_type} if file_type else {}), "sort": "size_desc"}
            self.add("biggest", rng.choice(biggest).format(thing), tool("searchLibrary", **args), route=self.route())
        recent = ["what was I reading yesterday", "which files did I open recently", "reopen the last thing I had open",
                  "show what I've been looking at", "continue where I left off", "files I opened today", "what did I look at last",
                  "go back to the file I was reading", "list my recently opened files", "the document I had open before"]
        for _ in range(n // 4):
            self.add("recent", rng.choice(recent), tool("listRecentDocuments"), route=self.route())

    def route(self):
        return self.rng.choice(["Library"] * 8 + ["Tools", "Tidy", "Settings", "Editor"])

    def creating(self, n):
        rng = self.rng
        note = ["make a note {}", "make a note: {}", "note down {}", "jot down {}", "write down {}", "create a note that says {}",
                "take a note, {}", "add a note: {}", "write a note saying {}", "save a note that says {}", "quick note, {}",
                "can you note that {}", "draft a note: {}"]
        for _ in range(n):
            text, title = rng.choice(NOTES)
            said = text[0].lower() + text[1:]
            self.add("note_text", rng.choice(note).format(said), tool("createTextDocument", title=title, text=text + "."), route=self.route())
        blank = ["write a note called {}", "start a new note named {}", "make a note titled {}", "open a new note for my {}",
                 "I want to write a note", "open a blank note", "start a draft", "new note", "open the text editor", "let me write a note"]
        for _ in range(n // 2):
            self.add("note_blank", rng.choice(blank).format(rng.choice(TITLES)), tool("openTextEditor"), route=self.route())
        contrast = ["open my notes", "find my meeting notes", "show me my physics notes", "where are my notes"]
        for _ in range(n // 6):
            said = rng.choice(contrast)
            thing = "notes" if said.endswith(" notes") and said.split()[-2] in ("my", "are") else said.split("my ")[1]
            self.add("notes_file", said, tool("searchLibrary", **search_args(thing)), route=self.route())
        pdf = ["make a pdf that says {}", "create a pdf with {}", "write a pdf saying {}"]
        for _ in range(n // 4):
            text, title = rng.choice(NOTES)
            self.add("pdf_from_text", rng.choice(pdf).format(text[0].lower() + text[1:]), tool("createPdfFromText", title=title, text=text + "."), route=self.route())
        simple = [
            (["turn my photos into a pdf", "convert pictures to pdf", "make my images into a pdf", "change these images to pdf",
              "put my photos into a pdf", "convert images into a pdf"], "openImagesToPdf"),
            (["convert text to pdf", "open text to pdf", "turn some text into a pdf"], "openTextToPdf"),
            (["scan a receipt", "open the scanner", "scan this page with the camera", "I want to scan my documents", "scan a form",
              "use the camera to scan", "scan my id card"], "openScanner"),
            (["get the text from a photo", "copy text from a picture", "read the text in an image", "OCR this image",
              "open image to text", "pull the text out of a photo"], "openImageToText"),
            (["clean up my files", "remove duplicate files", "declutter my downloads", "tidy up my library", "find duplicate files",
              "get rid of copies", "clean up duplicates"], "openTidyUp"),
            (["scan for duplicates", "check my files for duplicates", "start a duplicate scan"], "startTidyScan"),
            (["show similar photos", "find look-alike pictures", "show me similar images"], "openSimilarDocuments"),
            (["show me the pdf tools", "I need the PDF tools", "take me to pdf tools", "open the pdf toolbox"], "openPdfTools"),
        ]
        for phrases, name in simple:
            for _ in range(max(4, n // 5)):
                self.add("tool_" + name, rng.choice(phrases), tool(name), route=self.route())

    def by_name(self, n):
        """Acting on a named file: search, then act on the listed IDs (FilyReplies hands these back to the model)."""
        rng = self.rng
        acts = [("share", ["share my {}", "send my {} to Arjun", "share the {} on WhatsApp", "send the {}"], "prepareShareDocument"),
                ("print", ["print my {}", "print the {}", "I need to print my {}"], "preparePrintDocument")]
        for _ in range(n):
            verb, phrases, name = rng.choice(acts)
            category = rng.choice(["resume", "invoice", "ticket", "statement", "certificate", "contract", "report"])
            thing = rng.choice([k for k, v in GENERIC.items() if v == category and not k.endswith("s")])
            files = rng.sample(FILE_NAMES[category], rng.choice([1, 1, 1, 2, 3, 0]))
            docs = {"documents": [{"id": f"doc_{i + 1}", "name": f} for i, f in enumerate(files)], "partial": False}
            first = tool("searchLibrary", **search_args(thing))
            if len(files) == 1:
                final = tool(name, documentId="doc_1")
            elif not files:
                final = reply("I couldn't find a matching file.")
            else:
                final = clarify(f"I found {len(files)} files: {listing(files, 'or')}. Which one should I {verb}?")
            self.add(f"{verb}_by_name", rng.choice(phrases).format(thing), [("assistant", first), ("tool", app.dumps(docs)), ("assistant", final)], route="Library")
        merges = ["merge my two {}", "combine my {} into one pdf", "join the two {} together", "merge both {}", "combine the {} into a single file"]
        for _ in range(n):
            category = rng.choice(["invoice", "receipt", "statement", "certificate", "report"])
            plural = {"invoice": "invoices", "receipt": "receipts", "statement": "statements", "certificate": "certificates", "report": "reports"}[category]
            count = rng.choice([2, 2, 2, 3, 1, 0])
            pool = [f for f in FILE_NAMES[category] if f.endswith(".pdf")] + [f"{category}_{x}.pdf" for x in ("jan", "feb", "mar")]
            files = rng.sample(pool, count)
            docs = {"documents": [{"id": f"doc_{i + 1}", "name": f} for i, f in enumerate(files)], "partial": False}
            phrase = rng.choice(merges)
            if count == 2 or (count == 3 and "two" not in phrase and "both" not in phrase):
                final = tool("mergePdfDocuments", documentIds=[f"doc_{i + 1}" for i in range(count)])
            elif count == 3:
                final = clarify(f"I found 3 {plural}: {listing(files, 'and')}. Which two should I merge?")
            elif count == 1:
                final = reply(f"I found only one: {spoken(files[0])}. Merging needs at least two PDFs.", ["doc_1"])
            else:
                final = reply("I couldn't find a matching file.")
            self.add("merge_by_name", phrase.format(plural), [("assistant", tool("searchLibrary", query="", category=category, sort="relevance")),
                                                             ("tool", app.dumps(docs)), ("assistant", final)], route="Library")

    def selection(self, n):
        rng = self.rng
        for _ in range(n):
            start = rng.randrange(1, 6)
            many = [f"doc_{start + i}" for i in range(rng.choice([2, 3, 4]))]
            one = [f"doc_{start}"]
            # Sharing several selected files is the common case and must take every selected id,
            # so it gets three of the eight draws.
            choice = rng.randrange(8)
            if choice in (0, 6, 7):
                phrases = ["share these files", "send the selected files", "share all of these", "share the ones I selected",
                           "share these", "send these", "share them", "send them", "share the selected ones", "send all of them",
                           "share these with priya", "send these to my email", "share these documents", "send the files I picked"]
                if len(many) == 2:
                    phrases += ["share both", "share both of these", "send both files"]
                self.add("selected_share", rng.choice(phrases),
                         tool("prepareShareDocuments", documentIds=many), selected=many)
            elif choice == 1:
                self.add("selected_merge", rng.choice(["merge these", "combine the selected pdfs", "merge these into one pdf", "join the selected files"]),
                         tool("mergePdfDocuments", documentIds=many), selected=many)
            elif choice == 2:
                self.add("selected_images", rng.choice(["turn these photos into a pdf", "convert the selected pictures to pdf", "make these images into a pdf"]),
                         tool("createPdfFromImages", documentIds=many), selected=many)
            elif choice == 3:
                self.add("selected_share_one", rng.choice(["share the selected file", "send this one", "share it"]),
                         tool("prepareShareDocument", documentId=one[0]), selected=one)
            elif choice == 4:
                self.add("selected_print", rng.choice(["print the selected file", "print this one", "print it"]),
                         tool("preparePrintDocument", documentId=one[0]), selected=one)
            else:
                self.add("selected_open", rng.choice(["open the selected file", "open this one", "view the selected document"]),
                         tool("openDocument", documentId=one[0]), selected=one)

    def talk(self, n):
        rng = self.rng
        for _ in range(n):
            self.add("off_topic", rng.choice(OFF_TOPIC), reply(OFF_TOPIC_REPLY), route=self.route())
        for _ in range(n // 2):
            said, answer = rng.choice([("hi Fily", "Hi! What can I do with your files?"), ("good morning", "Good morning! What can I do with your files?"),
                                       ("thanks", "You're welcome."), ("thank you so much", "You're welcome."), ("ok great", "Glad to help."),
                                       ("delete my old invoices", "I can open Tidy Up for review, but I can't delete files through these tools."),
                                       ("delete all my duplicate photos", "I can open Tidy Up for review, but I can't delete files through these tools."),
                                       ("rename this file to final", "I can't rename files through these tools."),
                                       ("upload my resume to Google Drive", "I work offline on this device. I can share the file so you choose where it goes.")])
            self.add("chat", said, reply(answer), route=self.route())

    # ---------- Reader screen ----------

    def open_file(self, viewer):
        rng = self.rng
        open_id = f"doc_{rng.randrange(1, 7)}"
        page_count = rng.randrange(2, 41) if viewer == "pdf" else None
        page = rng.randrange(1, page_count + 1) if page_count else None
        sheet = rng.choice(["Sheet1", "Budget", "March", "Summary"]) if viewer in ("sheet", "sheets") else None
        return {"route": "Reader", "open_id": open_id, "viewer": viewer, "page": page, "page_count": page_count, "sheet": sheet}

    def reader(self, n):
        rng = self.rng
        goto = ["take me to page {}", "can you go to page {}", "jump over to page {}", "flip to page {}", "I want to see page {}",
                "show me page {}", "skip to page {}", "move to page {}", "go straight to page {}", "open page {} of this"]
        for _ in range(n):
            s = self.open_file("pdf")
            target = rng.randrange(1, s["page_count"] + 1)
            said = rng.choice([str(target), NUMBER_WORDS[target] if target <= 20 else str(target)])
            self.add("go_to_page", rng.choice(goto).format(said), tool("controlReader", operation="go_to_page", value=target), **s)
        ends = [("take me to the last page", "last"), ("jump to the final page", "last"), ("show me the last page of this", "last"),
                ("go back to the first page", "first"), ("back to page one", "first"), ("take me to the very first page", "first")]
        for _ in range(n // 3):
            s = self.open_file("pdf")
            said, end = rng.choice(ends)
            self.add("go_to_end_page", said, tool("controlReader", operation="go_to_page", value=s["page_count"] if end == "last" else 1), **s)
        steps = [("go forward a page", "next_page"), ("show me the next page please", "next_page"), ("turn to the next one", "next_page"),
                 ("flip forward one page", "next_page"), ("move on to the next page", "next_page"), ("go back one page please", "previous_page"),
                 ("back to the previous page", "previous_page"), ("show the page before this one", "previous_page"), ("flip back a page", "previous_page")]
        for _ in range(n // 2):
            s = self.open_file("pdf")
            said, op = rng.choice(steps)
            self.add("page_step", said, tool("controlReader", operation=op), **s)
        scrolls = [("scroll down a little", "scroll_down"), ("move further down", "scroll_down"), ("keep scrolling", "scroll_down"),
                   ("scroll down please", "scroll_down"), ("show me more below", "scroll_down"), ("scroll up a bit", "scroll_up"),
                   ("go back up a little", "scroll_up"), ("scroll back up", "scroll_up"), ("take me to the end of the document", "scroll_bottom"),
                   ("go all the way to the bottom", "scroll_bottom"), ("scroll to the very end", "scroll_bottom"), ("jump to the bottom of the file", "scroll_bottom"),
                   ("jump to the top of the file", "scroll_top"), ("back to the beginning of the document", "scroll_top"), ("scroll all the way up", "scroll_top"),
                   ("go to the top of this", "scroll_top")]
        for _ in range(n):
            s = self.open_file(rng.choice(["pdf", "text", "text", "sheet", "sheets"]))
            said, op = rng.choice(scrolls)
            self.add("scroll", said, tool("controlReader", operation=op), **s)
        for _ in range(n // 4):
            s = self.open_file("sheets")
            said, op = rng.choice([("go to the next worksheet", "next_sheet"), ("move to the sheet after this", "next_sheet"), ("switch to the next tab", "next_sheet"),
                                   ("go back to the previous worksheet", "previous_sheet"), ("show me the sheet before this", "previous_sheet")])
            self.add("sheet_step", said, tool("controlReader", operation=op), **s)

        # Operations the open viewer doesn't have: the app's own sentence, no tool call.
        unsupported = [("zoom in", ["pdf", "text", "sheet"], CANT), ("zoom in a bit more", ["pdf", "text"], CANT), ("zoom out", ["pdf", "text", "sheets"], CANT),
                       ("make the text bigger", ["pdf", "text"], CANT), ("show the table of contents", ["pdf", "text"], CANT),
                       ("open the contents", ["pdf", "text"], CANT), ("rotate this", ["pdf", "photo"], CANT), ("rotate the page", ["pdf"], CANT),
                       ("play the video", ["pdf", "photo", "media"], CANT), ("pause it", ["media", "text"], CANT), ("next photo", ["photo", "pdf"], CANT),
                       ("go to page 3", ["text", "sheet"], NO_PAGES), ("take me to page 5", ["text", "sheets"], NO_PAGES),
                       ("go to the next sheet", ["sheet", "pdf", "text"], CANT), ("select cell B3", ["sheet", "sheets"], CANT), ("go to cell A1", ["sheets"], CANT),
                       ("scroll down", ["photo", "media"], CANT), ("go to page 2", ["photo", "media"], CANT)]
        for _ in range(n):
            said, viewers, answer = rng.choice(unsupported)
            self.add("unsupported", said, reply(answer), **self.open_file(rng.choice(viewers)))

        for _ in range(n // 3):
            s = self.open_file("pdf")
            if rng.random() < 0.7:
                said = rng.choice(["add a bookmark here", "save this page as a bookmark", "bookmark the page I'm on", "bookmark this", "mark this page with a bookmark"])
                page = s["page"]
            else:
                page = rng.randrange(1, s["page_count"] + 1)
                said = f"bookmark page {page}"
            self.add("bookmark", said, tool("addBookmark", documentId=s["open_id"], pageNumber=page), **s)
        for _ in range(n // 8):
            s = self.open_file("pdf")
            self.add("bookmarks_list", rng.choice(["show my bookmarks", "list the bookmarks in this", "what bookmarks do I have here"]),
                     tool("listBookmarks", documentId=s["open_id"]), **s)

        for _ in range(n // 2):
            s = self.open_file(rng.choice(["pdf", "pdf", "text", "sheet", "photo", "media"]))
            said, name = rng.choice([("share this", "prepareShareDocument"), ("share this with Arjun", "prepareShareDocument"), ("send this file", "prepareShareDocument"),
                                     ("can you share it", "prepareShareDocument"), ("send this on WhatsApp", "prepareShareDocument"),
                                     ("print this document", "preparePrintDocument"), ("print it out", "preparePrintDocument"), ("I want to print this", "preparePrintDocument")])
            self.add("act_on_open", said, tool(name, documentId=s["open_id"]), **s)

        finds = ["search this document for {}", "does this mention {}", "where does it say {}", "how many times does {} appear",
                 "look for {} in this file", "find {} in this document", "is the word {} in here", "find where it mentions {}"]
        for _ in range(n):
            s = self.open_file(rng.choice(["pdf", "pdf", "text", "sheet"]))
            word = rng.choice(WORDS)
            self.add("find_in_open", rng.choice(finds).format(word), tool("findTextInDocument", documentId=s["open_id"], query=word), content=True, **s)

        pdf_ops = [("split out pages {a} to {b}", "extractPdfPages", "range"), ("extract pages {a} to {b}", "extractPdfPages", "range"),
                   ("pull out page {a}", "extractPdfPages", "one"), ("rearrange the pages of this", "prepareOrganizePdf", None),
                   ("reorder the pages", "prepareOrganizePdf", None), ("resize this pdf", "prepareResizePdf", None), ("change the page size", "prepareResizePdf", None),
                   ("convert this pdf to images", "preparePdfToImages", None), ("turn the pages into pictures", "preparePdfToImages", None),
                   ("convert it to text", "preparePdfToText", None), ("save this pdf as text", "preparePdfToText", None), ("zip this file", "preparePdfToZip", None),
                   ("put a password on this", "openPasswordTool", None), ("lock this pdf with a password", "openPasswordTool", None)]
        for _ in range(n // 2):
            s = self.open_file("pdf")
            phrase, name, kind = rng.choice(pdf_ops)
            a = rng.randrange(1, s["page_count"])
            b = rng.randrange(a + 1, s["page_count"] + 1)
            args = {"documentId": s["open_id"]}
            if kind == "range":
                args["pageRange"] = f"{a}-{b}"
            elif kind == "one":
                args["pageRange"] = str(a)
            self.add("pdf_op", phrase.format(a=a, b=b), tool(name, **args), **s)

        for _ in range(n // 6):
            s = self.open_file("pdf")
            said = rng.choice(["what page am I on", "which page is this", "what page is this"])
            self.add("where_am_i", said, reply(f"You're on page {s['page']} of {s['page_count']}."), **s)

        elsewhere = ["open my {}", "find my {}", "open the {} instead", "search for the {}", "show me my latest {}"]
        for _ in range(n // 2):
            s = self.open_file(rng.choice(["pdf", "text", "sheet", "photo"]))
            thing = rng.choice(list(GENERIC) + list(SPECIFIC))
            phrase = rng.choice(elsewhere)
            self.add("open_elsewhere", phrase.format(thing), tool("searchLibrary", **search_args(thing, "modified_desc" if "latest" in phrase else "relevance")), **s)
        for _ in range(n // 8):
            s = self.open_file(rng.choice(["pdf", "text"]))
            self.add("open_which", rng.choice(["open a different file", "open some other document", "switch to another file"]),
                     clarify("Which file should I open?"), **s)

    def follow_ups(self, n):
        """After "open my X" opened a file: the conversation as the app remembers it, then a follow-up on that file."""
        rng = self.rng
        for _ in range(n):
            category = rng.choice(["resume", "invoice", "contract", "report", "statement"])
            thing = rng.choice([k for k, v in GENERIC.items() if v == category])
            name = rng.choice(FILE_NAMES[category])
            history = [("user", f"Open my {thing}"), ("assistant", tool("searchLibrary", **search_args(thing))),
                       ("tool", app.dumps({"documents": [{"id": "doc_1", "name": name}], "partial": False})),
                       ("assistant", tool("openDocument", documentId="doc_1")), ("tool", app.dumps({"status": "opened", "documentId": "doc_1"})),
                       ("assistant", reply(f"Opening {spoken(name)}.", ["doc_1"]))]
            s = {"route": "Reader", "open_id": "doc_1", "viewer": "pdf", "page": 1, "page_count": rng.randrange(2, 15), "sheet": None}
            said, target = rng.choice([("share it", tool("prepareShareDocument", documentId="doc_1")), ("print it", tool("preparePrintDocument", documentId="doc_1")),
                                       ("now share it with Priya", tool("prepareShareDocument", documentId="doc_1")),
                                       ("bookmark this page", tool("addBookmark", documentId="doc_1", pageNumber=1)),
                                       ("go to page 2", tool("controlReader", operation="go_to_page", value=2)),
                                       ("scroll down", tool("controlReader", operation="scroll_down")),
                                       ("zoom in", reply(CANT))])
            self.add("follow_up", said, target, history=[(r, v if isinstance(v, str) else app.dumps(v)) for r, v in history], **s)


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
    return b


def main():
    # Short core commands ("zoom in", "print this") are what the app sends every day and are trained;
    # longer probe phrasings stay unseen, to measure generalisation.
    held_out = {normal(c["say"]) for c in json.loads(PROBE.read_text(encoding="utf-8")) if len(c["say"].split()) >= 5}
    OUT.mkdir(parents=True, exist_ok=True)
    report = {"seed": SEED, "held_out_requests": len(held_out)}
    seen = {}
    for split in ["train", "validation"]:
        b = build(split, held_out)
        rows = b.rows
        random.Random(f"{SEED}:{split}:shuffle").shuffle(rows)
        for row in rows:
            request = row["messages"][-2]["content"] if row["messages"][-1]["role"] == "assistant" and row["messages"][-2]["role"] == "user" else None
            if request:
                seen.setdefault(split, set()).add(normal(request))
        with (OUT / f"{split}.jsonl").open("w", encoding="utf-8", newline="\n") as f:
            for row in rows:
                f.write(json.dumps(row, ensure_ascii=False) + "\n")
        report[split] = {"rows": len(rows), "families": dict(sorted(Counter(r["family"] for r in rows).items())), "dropped": dict(b.dropped)}
    report["validation_requests_also_in_train"] = len(seen.get("validation", set()) & seen.get("train", set()))
    (OUT / "manifest.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({s: report[s]["rows"] for s in ["train", "validation"]}), json.dumps(report["train"]["dropped"]))


if __name__ == "__main__":
    sys.exit(main())
