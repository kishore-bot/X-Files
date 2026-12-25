"""The phone app's prompt, read from the Kotlin sources so training and evaluation match it byte for byte.

FilyPrompt.kt (policy, system, APP_STATE), FilyToolCatalog.kt (the schema the app sends),
ToolSelector.kt (which tools a request is offered), ToolExecutor.kt (supported tools) and
ReaderControl.kt (reader operations) are parsed, not copied, so a change to the app shows up here.
"""
import json
import re
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
FILY = REPO / "sharedLogic" / "src" / "commonMain" / "kotlin" / "com" / "xfiles" / "fily"


def _kotlin_strings(source):
    return "".join(json.loads(s) for s in re.findall(r'("(?:[^"\\]|\\.)*")', source))


_prompt = (FILY / "FilyPrompt.kt").read_text(encoding="utf-8")
POLICY = _kotlin_strings(re.search(r"const val POLICY =(.*?)\n\n", _prompt, re.S).group(1))
CATALOG = json.loads((FILY / "FilyToolCatalog.kt").read_text(encoding="utf-8").split('"""')[1])

_selector = (FILY / "ToolSelector.kt").read_text(encoding="utf-8")
RULES = [(re.compile(pattern), json.loads("[" + tools + "]"))
         for pattern, tools in re.findall(r'"""(.*?)""" to listOf\((.*?)\)', _selector)]
ELSEWHERE = re.compile(re.search(r'private val elsewhere = Regex\("""(.*?)"""\)', _selector).group(1))
QUESTION = re.compile(re.search(r'private val question = Regex\("""(.*?)"""\)', _selector).group(1))
MAX_TOOLS = int(re.search(r"MAX_TOOLS = (\d+)", _selector).group(1))
LIBRARY_TOOLS = {"searchLibrary", "openDocument", "listRecentDocuments"}
# Newer ToolSelector keeps a picked searchLibrary through the four-tool cut.
KEEPS_SEARCH = '"searchLibrary" in picked && "searchLibrary" !in offered' in _selector

_executor = (FILY / "ToolExecutor.kt").read_text(encoding="utf-8")
# The app passes a tidy helper, so getTidyReport is supported too.
SUPPORTED = set(json.loads("[" + re.search(r"val supported: Set<String> = setOf\((.*?)\)", _executor, re.S).group(1).strip().rstrip(",") + "]")) | {"getTidyReport"}

OPERATIONS = json.loads("[" + re.search(r"val OPERATIONS = listOf\((.*?)\)", (FILY / "ReaderControl.kt").read_text(encoding="utf-8"), re.S).group(1).strip().rstrip(",") + "]")

# What each viewer registers (androidApp FilyLibrary.kt, feature/reader ReaderScroll.kt, SheetGridRenderer.kt):
# a PDF takes page commands and scrolling, other scroll viewers take scrolling, a spreadsheet with
# several sheets also takes sheet changes. Photos, audio and video register nothing.
SCROLL = ["scroll_down", "scroll_up", "scroll_top", "scroll_bottom"]
VIEWERS = {
    "pdf": ["next_page", "previous_page", "go_to_page"] + SCROLL,
    "text": SCROLL,
    "sheet": SCROLL,
    "sheets": SCROLL + ["next_sheet", "previous_sheet"],
    "photo": [],
    "media": [],
}
VIEWERS = {k: [op for op in OPERATIONS if op in ops] for k, ops in VIEWERS.items()}

CAPABILITY_FACTS = {
    "offline": "Fily and its tools run on this device once installed.",
    "documents": "PDF, DOCX, XLSX, PPTX, ODT, ODS, ODP, EPUB, plain text and supported source files.",
    "media": "Local images, audio and video. Available tracks and decoding depend on the file and device.",
    "archives": "Browse and extract supported ZIP files.",
    "spreadsheet": "Read sheet values. Save XLSX edits as a new copy. Formulas use cached values.",
    "actions": "Use the offered tools and current reader operations. PDF preparation opens a review screen. A save requires app confirmation.",
}
for _key, _value in CAPABILITY_FACTS.items():
    assert f'put("{_key}", "{_value}")' in _prompt, f"capabilityFacts.{_key} changed in FilyPrompt.kt"


def dumps(value):
    """kotlinx.serialization's compact form: no spaces, non-ASCII written as is."""
    return json.dumps(value, separators=(",", ":"), ensure_ascii=False)


def system(tools):
    """FilyPrompt.system."""
    return POLICY + "\nTOOLS=" + dumps({name: CATALOG[name] for name in tools})


def select(request, open_id=None, capabilities=()):
    """ToolSelector.select."""
    text = request.lower()
    about_open = open_id is not None and not ELSEWHERE.search(text)
    matched = [t for regex, tools in RULES if regex.search(text) for t in tools if not (about_open and t in LIBRARY_TOOLS)]
    if open_id is not None:
        base = ["getDocumentExcerpt", "findTextInDocument"] + ([] if about_open else ["searchLibrary"])
    else:
        base = ["searchLibrary", "openDocument", "listRecentDocuments"]
    picked = []
    for name in matched + base:
        if name in SUPPORTED and (name != "controlReader" or capabilities) and name not in picked:
            picked.append(name)
    offered = picked[:MAX_TOOLS]
    if KEEPS_SEARCH and "searchLibrary" in picked and "searchLibrary" not in offered:
        offered = offered[:-1] + ["searchLibrary"]
    return offered


def reads_open_file(request, open_id=None):
    """ToolSelector.readsOpenFile: the app reads the open file itself and the model only writes the answer."""
    if open_id is None:
        return False
    text = request.lower().strip()
    if ELSEWHERE.search(text):
        return False
    matched = {t for regex, tools in RULES if regex.search(text) for t in tools}
    if "toSet() - libraryTools" in _selector:
        matched -= LIBRARY_TOOLS
    return bool(QUESTION.search(text)) if not matched else matched == {"getDocumentExcerpt"}


STATE_KEYS = ["enabled", "contentAllowed", "today", "capabilityFacts", "authorizedIds", "selectedDocumentId", "openFileName",
              "screen", "section", "page", "sheet", "cell", "selectedFileIds", "listed", "lastAction", "pdfSaveStatus",
              "pageCount", "readerCapabilities"]
_app_state_source = re.search(r"fun appState\(.*?return \"APP_STATE=", _prompt, re.S).group(0)
_kotlin_keys = [k for k in re.findall(r'put\("(\w+)"', _app_state_source)
                if k not in CAPABILITY_FACTS and k not in ("action", "status", "id", "name")]
assert _kotlin_keys == STATE_KEYS, f"FilyPrompt.appState key order changed: {_kotlin_keys}"


def app_state(today, route, open_id=None, page=None, page_count=None, capabilities=(), sheet=None,
              selected=(), last_action=None, enabled=True, content=True, open_name=None, section=None, listed=()):
    """FilyPrompt.appState, keys in the app's order. listed: [(id, name)] of the files on screen, top first."""
    state = {"enabled": enabled, "contentAllowed": content, "today": today, "capabilityFacts": CAPABILITY_FACTS}
    ids = list(dict.fromkeys(([open_id] if open_id else []) + list(selected) + [i for i, _ in listed]))
    if ids:
        state["authorizedIds"] = ids
    if open_id:
        state["selectedDocumentId"] = open_id
    if open_name:
        state["openFileName"] = open_name
    if route:
        state["screen"] = route
    if section:
        state["section"] = section
    if page is not None:
        state["page"] = page
    if sheet is not None:
        state["sheet"] = sheet
    if selected:
        state["selectedFileIds"] = list(selected)
    if listed:
        state["listed"] = [{"id": i, "name": n} for i, n in listed]
    if last_action:
        state["lastAction"] = {"action": last_action[0], "status": last_action[1]}
    if page_count is not None:
        state["pageCount"] = page_count
    if capabilities:
        state["readerCapabilities"] = list(capabilities)
    return state


def render(system_text, turns):
    """FilyPrompt.render: ChatML ending with the assistant's open turn (llama.cpp adds the BOS token)."""
    out = "<|im_start|>system\n" + system_text + "<|im_end|>\n"
    for role, content in turns:
        out += "<|im_start|>" + role + "\n" + content + "<|im_end|>\n"
    return out + "<|im_start|>assistant\n"


def grammar(tools):
    """FilyGrammar.forTools: the GBNF the app constrains every answer with."""
    kinds = (["tool"] if tools else []) + ["reply", "clarify"]
    lines = [r'root ::= "{\"kind\":" ( ' + " | ".join(kinds) + r' ) "}"']
    if tools:
        lines.append(r'tool ::= "\"tool\",\"name\":" name ",\"arguments\":" object')
        lines.append("name ::= " + " | ".join('"\\"' + t + '\\""' for t in tools))
    lines += [r'reply ::= "\"reply\",\"text\":" string ",\"citations\":" strings',
              r'clarify ::= "\"clarify\",\"text\":" string',
              r'object ::= "{" ( pair ( "," pair )* )? "}"',
              r'pair ::= string ":" value',
              r'value ::= object | array | string | number | "true" | "false" | "null"',
              r'array ::= "[" ( value ( "," value )* )? "]"',
              r'strings ::= "[" ( string ( "," string )* )? "]"',
              r'string ::= "\"" ( [^"\\\x00-\x1F] | "\\" ( ["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] ) )* "\""',
              r'number ::= "-"? [0-9]+ ( "." [0-9]+ )? ( [eE] [-+]? [0-9]+ )?']
    return "\n".join(lines) + "\n"


def thinking_grammar():
    """FilyGrammar.thinking: after "<think>\\n" ends the prompt, the rest of the thought, then a reply or a question back."""
    return (r'root ::= [^<]+ "</think>\n\n{\"kind\":" ( reply | clarify ) "}"' + "\n"
            + grammar([]).split("\n", 1)[1])


_grammar_source = (FILY / "FilyGrammar.kt").read_text(encoding="utf-8")
for _line in grammar(["x"]).splitlines():
    if not _line.startswith(("root", "name")):
        assert _line in _grammar_source, f"FilyGrammar.kt changed: {_line}"
assert thinking_grammar().split("\n", 1)[0] in _grammar_source, "FilyGrammar.thinking changed"
