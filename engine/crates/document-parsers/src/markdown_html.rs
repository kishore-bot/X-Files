//! Markdown as a rendered page: GitHub Flavored Markdown (tables, task lists,
//! strikethrough, footnotes, heading ids) in a polished VS-Code-inspired style
//! with light and dark mode, professional typography, and refined code blocks.
//!
//! The preview renders Markdown and keeps fenced source literal. Both mobile
//! viewers can display the resulting self-contained page with scripting off.

use std::cell::Cell;
use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;

use pulldown_cmark::{CodeBlockKind, Event, Options, Parser, Tag, TagEnd, html};
use pulldown_latex::config::DisplayMode;
use pulldown_latex::{RenderConfig, Storage};

use crate::markdown_extensions::{legacy_math, simple_tables};

mod flowchart;

/// The resource name the viewer asks for.
pub(crate) const PREVIEW_RESOURCE: &str = "ezfiles:preview.html";

const CSS: &str = "\
:root{--bg:#fcfdfe;--fg:#202732;--fg-muted:#525e6e;\
--border:#adb8c5;--border-light:#dce3ea;\
--code-bg:#edf2f7;--code-border:#dce3ea;\
--link:#175a89;--blockquote-border:#347eaa;\
--table-header-bg:#edf2f7;--table-stripe:#f4f7fa;\
--hl-kw:#17488a;--hl-st:#236b46;--hl-cm:#606e7f;--hl-nu:#86463b;--hl-an:#795914;--hl-ty:#0d6275;--hl-fn:#68469f}\
";

const DARK_COLORS: &str = "\
--bg:#17191d;--fg:#e4e7ed;--fg-muted:#b0b8c5;\
--border:#4a5463;--border-light:#343c47;\
--code-bg:#232831;--code-border:#353d48;\
--link:#8acaf3;--blockquote-border:#509ac7;\
--table-header-bg:#232831;--table-stripe:#1d2229;\
--hl-kw:#e9ad91;--hl-st:#a4d1ad;--hl-cm:#a6aebb;--hl-nu:#efc680;--hl-an:#e0ce80;--hl-ty:#8cd4d7;--hl-fn:#cbb7fa";

const PAGE_CSS: &str = "\
html{-webkit-text-size-adjust:100%}\
body{margin:0;background:var(--bg);color:var(--fg);\
font:16px/1.55 -apple-system,Roboto,'Noto Sans',system-ui,sans-serif;\
overflow-wrap:break-word;-webkit-font-smoothing:antialiased}\
.markdown-body{box-sizing:border-box;max-width:944px;margin:0 auto;padding:clamp(22px,4vw,36px) clamp(16px,4.4vw,36px) 48px}\
.markdown-body>*:first-child{margin-top:0!important}\
h1,h2,h3,h4,h5,h6{margin:1.35em 0 .55em;font-weight:650;line-height:1.23;letter-spacing:-.018em}\
h1{font-size:1.9em;padding-bottom:.4em;border-bottom:1px solid var(--border-light)}\
h2{font-size:1.45em;padding-bottom:.35em;border-bottom:1px solid var(--border-light)}\
h3{font-size:1.25em}h4{font-size:1em}h5{font-size:.875em}h6{font-size:.85em;color:var(--fg-muted)}\
p,blockquote,ul,ol,dl,table,pre,details{margin:0 0 16px}\
a{color:var(--link);text-underline-offset:2px;text-decoration-thickness:1px}\
strong{font-weight:600}em{font-style:italic}\
blockquote{margin-left:0;padding:.5em 1em;color:var(--fg-muted);\
border-left:3px solid var(--blockquote-border);background:var(--code-bg);border-radius:0 6px 6px 0}\
blockquote>:last-child{margin-bottom:0}\
ul,ol{padding-left:2em}li+li{margin-top:.25em}\
li>input[type=checkbox]{margin:0 .35em .25em -1.4em;vertical-align:middle;\
accent-color:var(--link);pointer-events:none}\
ul:has(>li>input[type=checkbox]){list-style:none;padding-left:1.4em}\
hr{height:2px;padding:0;margin:28px 0;background:var(--border-light);border:0;border-radius:1px}\
code,tt{padding:.2em .4em;margin:0;font-size:85%;white-space:break-spaces;\
background:var(--code-bg);border-radius:6px;border:1px solid var(--code-border);\
font-family:ui-monospace,'JetBrains Mono','Roboto Mono','Cascadia Code',Menlo,Consolas,monospace}\
pre{padding:16px;overflow:auto;font-size:13px;line-height:1.5;\
background:var(--code-bg);border-radius:8px;border:1px solid var(--code-border)}\
pre code{padding:0;background:transparent;border:none;font-size:100%;white-space:pre}\
table{display:block;max-width:100%;overflow-x:auto;border-spacing:0;border-collapse:collapse}\
th{font-weight:650;text-align:start;background:var(--table-header-bg);border-bottom:1px solid var(--border)}\
th,td{padding:.48em .7em;vertical-align:top}\
tbody tr+tr{border-top:1px solid var(--border-light)}\
tbody tr:nth-child(2n){background:var(--table-stripe)}\
img{max-width:100%;box-sizing:content-box;display:block;margin:0 auto;border-radius:6px}\
del{color:var(--fg-muted);text-decoration:line-through}\
sup{font-size:75%;line-height:0;vertical-align:super}\
.footnote-definition{font-size:85%;color:var(--fg-muted);padding:8px 0;border-top:1px solid var(--border-light)}\
.footnote-definition-label{vertical-align:super;font-size:75%;margin-right:6px;color:var(--link);font-weight:600}\
math{font-family:math,'STIX Two Math','Cambria Math',serif}\
.math-display{display:flex;max-width:100%;overflow-x:auto;padding:.5em .2em;margin:.15em 0}\
.math-display>math,.math-display>.math-box{flex:none;width:max-content;margin-inline:auto}\
.math-box{display:inline-block;border:1px solid var(--border);border-radius:4px;padding:.25em .55em}\
.math-fallback{white-space:pre-wrap;overflow-wrap:anywhere}\
.flowchart{overflow:auto;max-width:100%;margin:0 0 16px;padding:8px 0;overscroll-behavior-x:contain}\
.flowchart svg{display:block;max-width:none;margin-inline:auto}\
.flow-node{fill:var(--code-bg);stroke:var(--border);stroke-width:1.4}\
.flow-edge{fill:none;stroke:var(--link);stroke-width:1.5}\
.flow-arrow{fill:var(--link)}\
.flow-label{fill:var(--fg);font:13px system-ui,sans-serif;text-anchor:middle}\
.kw{color:var(--hl-kw)}.st{color:var(--hl-st)}.cm{color:var(--hl-cm);font-style:italic}\
.nu{color:var(--hl-nu)}.an{color:var(--hl-an)}.ty{color:var(--hl-ty)}.fn{color:var(--hl-fn)}";

const SOURCE_CSS: &str = "\
.source{display:grid;grid-template-columns:max-content minmax(max-content,1fr);width:max-content;min-width:100%;min-height:100vh}\
.source pre{margin:0;border:0;border-radius:0;box-sizing:border-box;overflow:visible;\
font:13px/1.55 ui-monospace,'SFMono-Regular',Menlo,monospace;tab-size:4}\
.source .numbers{position:sticky;left:0;align-self:stretch;user-select:none;-webkit-user-select:none;\
padding:14px 12px;text-align:right;color:var(--fg-muted);border-right:1px solid var(--border);background:var(--code-bg)}\
.source .code{padding:14px 20px 40px 14px;background:var(--bg);color:var(--fg);white-space:pre}";

/// A self-contained, read-only Markdown preview.
pub fn render(text: &str) -> String {
    let options = Options::ENABLE_TABLES
        | Options::ENABLE_STRIKETHROUGH
        | Options::ENABLE_TASKLISTS
        | Options::ENABLE_FOOTNOTES
        | Options::ENABLE_HEADING_ATTRIBUTES
        | Options::ENABLE_MATH;
    let text = simple_tables(text, options);
    let (text, mut formulas) = legacy_math(&text, options);
    // Fenced code gets coloured spans; everything else is pulldown-cmark's own HTML.
    let mut events = Vec::new();
    let mut code: Option<(String, String)> = None;
    for (event, range) in Parser::new_ext(&text, options).into_offset_iter() {
        match (&mut code, event) {
            (None, Event::Start(Tag::CodeBlock(kind))) => {
                let lang = match kind {
                    CodeBlockKind::Fenced(info) => info.split_whitespace().next().unwrap_or("").to_ascii_lowercase(),
                    CodeBlockKind::Indented => String::new(),
                };
                code = Some((lang, String::new()));
            }
            (Some((_, body)), Event::Text(t)) => body.push_str(&t),
            (Some(_), Event::End(TagEnd::CodeBlock)) => {
                let (lang, body) = code.take().unwrap_or_default();
                if lang == "mermaid" && let Some(diagram) = flowchart::render(&body) {
                    events.push(Event::Html(diagram.into()));
                    continue;
                }
                let mut html = String::from("<pre><code");
                if !lang.is_empty() {
                    let _ = write!(html, " class=\"language-{}\"", escape(&lang));
                }
                html.push('>');
                highlight(&lang, &body, &mut html);
                html.push_str("</code></pre>\n");
                events.push(Event::Html(html.into()));
            }
            (Some(_), _) => {}
            (None, Event::Code(_)) if formulas.contains_key(&range.start) => {
                if let Some(formula) = formulas.remove(&range.start) {
                    events.push(Event::Html(render_math(&formula.latex, formula.block).into()));
                }
            }
            (None, Event::InlineMath(latex)) => events.push(Event::Html(render_math(&latex, false).into())),
            (None, Event::DisplayMath(latex)) => events.push(Event::Html(render_math(&latex, true).into())),
            (None, Event::Html(_) | Event::InlineHtml(_)) => {}
            (None, event) => events.push(event),
        }
    }
    add_heading_ids(&mut events);
    let mut body = String::with_capacity(text.len() * 3 / 2);
    html::push_html(&mut body, events.into_iter());
    page(&format!("<article class=\"markdown-body\">{body}</article>"), "")
}

fn render_math(latex: &str, block: bool) -> String {
    const MAX_FORMULA_BYTES: usize = 16 * 1024;
    let latex = latex.trim();
    let boxed = boxed_body(latex);
    let math = if latex.is_empty() || latex.len() > MAX_FORMULA_BYTES {
        None
    } else {
        // Keep the rest of the article visible if a formula trips the TeX renderer.
        std::panic::catch_unwind(|| formula_mathml(boxed.unwrap_or(latex), block)).unwrap_or(None)
    };
    let math = match math {
        Some(math) if boxed.is_some() => format!("<span class=\"math-box\">{math}</span>"),
        Some(math) => math,
        None => format!("<code class=\"math-fallback\">{}</code>", escape(latex)),
    };
    if block { format!("<span class=\"math-display\">{math}</span>") } else { math }
}

fn formula_mathml(latex: &str, block: bool) -> Option<String> {
    let storage = Storage::new();
    let failed = Cell::new(false);
    let parsed = pulldown_latex::Parser::new(latex, &storage).inspect(|event| {
        if event.is_err() {
            failed.set(true);
        }
    });
    let config = RenderConfig {
        display_mode: if block { DisplayMode::Block } else { DisplayMode::Inline },
        ..RenderConfig::default()
    };
    let mut math = String::new();
    pulldown_latex::push_mathml(&mut math, parsed, config).ok()?;
    (!failed.get()).then_some(math)
}

/// Display a box around an entire formula without relying on MathML enclosure support.
fn boxed_body(latex: &str) -> Option<&str> {
    let body = latex.strip_prefix(r"\boxed")?.trim_start().strip_prefix('{')?.strip_suffix('}')?;
    let mut depth = 0;
    let mut chars = body.chars();
    while let Some(c) = chars.next() {
        match c {
            '\\' => { chars.next(); }
            '{' => depth += 1,
            '}' if depth == 0 => return None,
            '}' => depth -= 1,
            _ => {}
        }
    }
    (depth == 0).then_some(body)
}

fn add_heading_ids(events: &mut [Event<'_>]) {
    let mut used = HashSet::new();
    let mut suffixes = HashMap::new();
    for index in 0..events.len() {
        let Event::Start(Tag::Heading { id, .. }) = &events[index] else { continue };
        let base = id.as_ref().map(|id| id.to_string()).unwrap_or_else(|| {
            events[index + 1..]
                .iter()
                .take_while(|event| !matches!(event, Event::End(TagEnd::Heading(_))))
                .filter_map(|event| match event {
                    Event::Text(text) | Event::Code(text) => Some(text.as_ref()),
                    _ => None,
                })
                .collect::<String>()
                .trim()
                .chars()
                .flat_map(char::to_lowercase)
                .filter_map(|c| match c {
                    c if c.is_whitespace() => Some('-'),
                    '-' | '_' => Some(c),
                    c if c.is_alphanumeric() => Some(c),
                    _ => None,
                })
                .collect()
        });
        let mut anchor = base.clone();
        while !used.insert(anchor.clone()) {
            let suffix = suffixes.entry(base.clone()).or_insert(0);
            *suffix += 1;
            anchor = format!("{base}-{suffix}");
        }
        if let Event::Start(Tag::Heading { id, attrs, .. }) = &mut events[index] {
            *id = Some(anchor.into());
            attrs.clear();
        }
    }
}

/// Source with a separate line-number gutter, so copied code contains only source.
pub fn render_source(text: &str, language: &str) -> String {
    let text = text.replace("\r\n", "\n").replace('\r', "\n");
    let mut numbers = String::new();
    for line in 1..=text.bytes().filter(|&byte| byte == b'\n').count() + 1 {
        let _ = writeln!(numbers, "{line}");
    }
    let mut code = String::new();
    highlight(language, &text, &mut code);
    page(
        &format!("<div class=\"source\"><pre class=\"numbers\" aria-hidden=\"true\">{numbers}</pre><pre class=\"code\"><span>{code}</span></pre></div>"),
        SOURCE_CSS,
    )
}

fn page(body: &str, extra_css: &str) -> String {
    format!(
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\
         <meta name=\"color-scheme\" content=\"light dark\">\
         <meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\">\
         <style>{CSS}:root[data-theme=dark]{{{DARK_COLORS}}}\
         @media(prefers-color-scheme:dark){{:root:not([data-theme]){{{DARK_COLORS}}}}}\
         {PAGE_CSS}{extra_css}</style></head><body>{body}</body></html>"
    )
}

fn escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            c => out.push(c),
        }
    }
    out
}

const KEYWORDS: &[&str] = &[
    "abstract",
    "actual",
    "and",
    "as",
    "async",
    "await",
    "break",
    "case",
    "catch",
    "class",
    "companion",
    "const",
    "continue",
    "data",
    "def",
    "default",
    "defer",
    "del",
    "do",
    "elif",
    "else",
    "enum",
    "except",
    "expect",
    "export",
    "extends",
    "extern",
    "false",
    "final",
    "finally",
    "fn",
    "for",
    "from",
    "fun",
    "func",
    "function",
    "go",
    "if",
    "impl",
    "implements",
    "import",
    "in",
    "inline",
    "interface",
    "internal",
    "is",
    "lambda",
    "let",
    "loop",
    "match",
    "mod",
    "module",
    "mut",
    "new",
    "nil",
    "None",
    "not",
    "null",
    "object",
    "open",
    "or",
    "override",
    "package",
    "pass",
    "private",
    "protected",
    "pub",
    "public",
    "raise",
    "return",
    "sealed",
    "self",
    "Self",
    "static",
    "struct",
    "super",
    "suspend",
    "switch",
    "this",
    "throw",
    "throws",
    "trait",
    "True",
    "False",
    "true",
    "try",
    "type",
    "typeof",
    "use",
    "val",
    "var",
    "void",
    "when",
    "where",
    "while",
    "with",
    "yield",
    "crate",
    "ref",
    "dyn",
    "unsafe",
    "const",
    "readonly",
    "echo",
    "then",
    "fi",
    "esac",
    "done",
    "local",
    "export",
    "select",
    "SELECT",
    "FROM",
    "WHERE",
    "INSERT",
    "UPDATE",
    "DELETE",
    "CREATE",
    "TABLE",
    "JOIN",
    "ON",
    "AND",
    "OR",
    "NOT",
    "NULL",
    "ORDER",
    "BY",
    "GROUP",
    "INTO",
    "VALUES",
];

/// A light, language-agnostic colouring: comments, strings, numbers,
/// keywords, annotations and capitalised type names.
fn highlight(lang: &str, code: &str, out: &mut String) {
    let hash_comments = matches!(
        lang,
        "py" | "python"
            | "sh"
            | "bash"
            | "zsh"
            | "shell"
            | "yaml"
            | "yml"
            | "toml"
            | "ruby"
            | "rb"
            | "r"
            | "perl"
            | "ini"
            | "properties"
            | "dockerfile"
            | "makefile"
    );
    let dash_comments = matches!(lang, "sql" | "lua" | "haskell" | "hs");
    if matches!(lang, "" | "text" | "txt" | "plain" | "markdown" | "md" | "diff" | "csv") {
        out.push_str(&escape(code));
        return;
    }
    let chars: Vec<char> = code.chars().collect();
    let mut i = 0;
    let span = |out: &mut String, class: &str, s: &str| {
        let _ = write!(out, "<span class=\"{class}\">{}</span>", escape(s));
    };
    while i < chars.len() {
        let c = chars[i];
        let rest_starts = |p: &str| p.chars().enumerate().all(|(k, pc)| chars.get(i + k) == Some(&pc));
        let line_comment = rest_starts("//") || (hash_comments && c == '#') || (dash_comments && rest_starts("--"));
        if line_comment {
            let end = chars[i..].iter().position(|&x| x == '\n').map_or(chars.len(), |p| i + p);
            span(out, "cm", &chars[i..end].iter().collect::<String>());
            i = end;
        } else if rest_starts("/*") || rest_starts("<!--") {
            let close: &[char] = if c == '/' { &['*', '/'] } else { &['-', '-', '>'] };
            let start = i + if c == '/' { 2 } else { 4 };
            let end = chars[start..].windows(close.len()).position(|part| part == close)
                .map_or(chars.len(), |offset| start + offset + close.len());
            span(out, "cm", &chars[i..end].iter().collect::<String>());
            i = end;
        } else if c == '"' || c == '\'' || c == '`' {
            let mut j = i + 1;
            while j < chars.len() && chars[j] != c && !(c != '`' && chars[j] == '\n') {
                if chars[j] == '\\' {
                    j += 1;
                }
                j += 1;
            }
            let end = (j + 1).min(chars.len());
            span(out, "st", &chars[i..end].iter().collect::<String>());
            i = end;
        } else if c.is_ascii_digit() && (i == 0 || !(chars[i - 1].is_alphanumeric() || chars[i - 1] == '_')) {
            let mut j = i;
            while j < chars.len() && (chars[j].is_ascii_alphanumeric() || chars[j] == '.' || chars[j] == '_') {
                j += 1;
            }
            span(out, "nu", &chars[i..j].iter().collect::<String>());
            i = j;
        } else if c == '@' && chars.get(i + 1).is_some_and(|n| n.is_alphabetic()) {
            let mut j = i + 1;
            while j < chars.len() && (chars[j].is_alphanumeric() || chars[j] == '_' || chars[j] == '.') {
                j += 1;
            }
            span(out, "an", &chars[i..j].iter().collect::<String>());
            i = j;
        } else if c.is_alphabetic() || c == '_' {
            let mut j = i;
            while j < chars.len() && (chars[j].is_alphanumeric() || chars[j] == '_') {
                j += 1;
            }
            let word: String = chars[i..j].iter().collect();
            if KEYWORDS.contains(&word.as_str()) {
                span(out, "kw", &word);
            } else if word.len() >= 2
                && word.as_bytes()[0].is_ascii_uppercase()
                && word[1..].chars().any(|c| c.is_ascii_lowercase())
            {
                span(out, "ty", &word);
            } else if chars.get(j) == Some(&'(') {
                span(out, "fn", &word);
            } else {
                out.push_str(&escape(&word));
            }
            i = j;
        } else {
            out.push_str(&escape(&c.to_string()));
            i += 1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::render;

    fn page(md: &str) -> String {
        render(md)
    }

    #[test]
    fn github_flavoured_markdown_renders() {
        let html = page(
            "# Title\n\n- [x] done\n- [ ] todo\n\n| a | b |\n|---|--:|\n| 1 | 2 |\n\n~~old~~ text[^1]\n\n[^1]: note\n",
        );
        assert!(html.contains("<h1 id=\"title\">Title</h1>"));
        assert!(html.contains("type=\"checkbox\"") && html.contains("checked"));
        assert!(html.contains("<table>") && html.contains("style=\"text-align: right\""));
        assert!(html.contains("<del>old</del>"));
        assert!(html.contains("footnote-definition"));
        assert!(html.contains("class=\"markdown-body\""));
    }

    #[test]
    fn fenced_code_is_coloured_and_escaped() {
        let html = page("```kotlin\n@Composable\nfun main() { val s = \"<b>\" // hi\n  return 42 }\n```\n");
        assert!(html.contains("<code class=\"language-kotlin\">"));
        assert!(html.contains("<span class=\"an\">@Composable</span>"));
        assert!(html.contains("<span class=\"kw\">fun</span>"));
        assert!(html.contains("<span class=\"fn\">main</span>"));
        assert!(html.contains("<span class=\"st\">&quot;&lt;b&gt;&quot;</span>"));
        assert!(html.contains("<span class=\"cm\">// hi</span>"));
        assert!(html.contains("<span class=\"nu\">42</span>"));
        let plain = page("```\n<script>x</script>\n```\n");
        assert!(plain.contains("&lt;script&gt;"));
    }

    #[test]
    fn type_names_and_dark_mode_css() {
        let html = page("```rust\nlet m: HashMap<String, Vec<i32>> = HashMap::new();\n```\n");
        assert!(html.contains("<span class=\"ty\">HashMap</span>"));
        assert!(html.contains("<span class=\"ty\">String</span>"));
        assert!(html.contains("<span class=\"ty\">Vec</span>"));
        assert!(html.contains("<span class=\"kw\">let</span>"));
        assert!(html.contains("prefers-color-scheme:dark"), "dark mode CSS must be present");
        assert!(html.contains("--hl-kw"), "CSS custom properties must be present");
    }

    #[test]
    fn academic_markdown_renders_inline_display_and_pandoc_math() {
        let html = page(concat!(
            "The slope is $f_x$ and the direction is ",
            "`\\hat `{=tex}i.\n\n",
            "\\[ `\\boxed{\\frac{1}{2}+x^2}`{=tex} \\]\n\n",
            "\\[\n```{=tex}\n\\begin{aligned}\n",
            "a&=1\\\\\nb&=2\n",
            "\\end{aligned}\n```\n\\]\n\n",
            "```text\n\\[ literal \\]\n```\n",
        ));
        assert_eq!(html.matches("class=\"math-display\"").count(), 2);
        assert!(html.contains("<msub"));
        assert!(html.contains("<mover"));
        assert!(html.contains("<mfrac"));
        assert!(html.contains("class=\"math-box\""));
        assert!(html.contains("<msup"));
        assert!(html.contains("<mtable"));
        assert!(html.contains("\\[ literal \\]"));
        assert!(!html.contains("{=tex}"));
    }

    #[test]
    fn pandoc_simple_table_uses_the_columns_of_the_divider() {
        let html = page("Summary:\n\n  Term       Meaning\n  ---------- -------------\n  Slope      Rate of change\n  Gradient   Vector\n");
        assert!(html.contains("<th>Term</th>"));
        assert!(html.contains("<td>Rate of change</td>"));
        assert!(html.contains("<td>Gradient</td>"));
    }

    #[test]
    fn renders_offline_flowcharts_and_preserves_unsupported_diagrams() {
        let html = page(
            "```mermaid\nflowchart LR\nA[A & B] --> C[Reader]\nA --> D[Search]\n```\n",
        );
        assert!(html.contains("<div class=\"flowchart\"><svg"));
        assert!(html.contains(">A &amp; B</text>"));
        assert_eq!(html.matches("class=\"flow-arrow\"").count(), 2);

        let unsupported = page("```mermaid\nflowchart LR\nA --> B --> A\n```\n");
        assert!(unsupported.contains("<code class=\"language-mermaid\">"));
        assert!(!unsupported.contains("<svg"));
    }
}
