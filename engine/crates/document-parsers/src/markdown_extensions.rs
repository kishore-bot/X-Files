//! Preview-only support for Pandoc simple tables and raw TeX.

use std::borrow::Cow;
use std::collections::HashMap;
use std::fmt::Write as _;
use std::ops::Range;

use pulldown_cmark::{CodeBlockKind, Event, Options, Parser, Tag, TagEnd};

pub(super) struct Formula {
    pub latex: String,
    pub block: bool,
}

struct SourceSpan {
    range: Range<usize>,
    formula: Option<Formula>,
}

/// Converts Pandoc's space-aligned simple tables to pipe tables before the HTML pass.
pub(super) fn simple_tables(source: &str, options: Options) -> Cow<'_, str> {
    if !source.contains("--- ") {
        return Cow::Borrowed(source);
    }
    let mut output = String::new();
    let mut copied = 0;
    for (event, range) in Parser::new_ext(source, options).into_offset_iter() {
        if !matches!(event, Event::Rule) {
            continue;
        }
        let divider_start = line_start(source, range.start);
        let Some(previous) = divider_start.checked_sub(1) else { continue };
        let start = line_start(source, previous);
        if start < copied {
            continue;
        }
        let Some(newline) = source[divider_start..].find('\n') else { continue };
        let body_start = divider_start + newline + 1;
        let Some((table, consumed)) =
            simple_table(&source[start..divider_start], &source[divider_start..body_start], &source[body_start..])
        else {
            continue;
        };
        output.push_str(&source[copied..start]);
        output.push_str(&table);
        copied = body_start + consumed;
    }
    if copied == 0 {
        return Cow::Borrowed(source);
    }
    output.push_str(&source[copied..]);
    Cow::Owned(output)
}

fn line_start(source: &str, before: usize) -> usize {
    source[..before].rfind('\n').map_or(0, |newline| newline + 1)
}

fn simple_table(heading: &str, divider: &str, body: &str) -> Option<(String, usize)> {
    let divider = divider.trim_end_matches(['\r', '\n']);
    if !divider.bytes().all(|byte| matches!(byte, b'-' | b' ')) {
        return None;
    }
    let starts: Vec<usize> = divider
        .bytes()
        .enumerate()
        .filter(|&(at, byte)| byte == b'-' && (at == 0 || divider.as_bytes()[at - 1] == b' '))
        .map(|(at, _)| at)
        .collect();
    if !(2..=32).contains(&starts.len()) || divider.split_whitespace().any(|part| part.len() < 3) {
        return None;
    }
    let mut table = String::new();
    table_row(&mut table, heading.trim_end_matches(['\r', '\n']), &starts)?;
    table.push('|');
    for _ in &starts {
        table.push_str(" --- |");
    }
    table.push('\n');
    let mut consumed = 0;
    for line in body.split_inclusive('\n').take_while(|line| !line.trim().is_empty()) {
        table_row(&mut table, line.trim_end_matches(['\r', '\n']), &starts)?;
        consumed += line.len();
    }
    (consumed > 0).then_some((table, consumed))
}

fn table_row(out: &mut String, line: &str, starts: &[usize]) -> Option<()> {
    let cells: Vec<usize> = line.char_indices().map(|(at, _)| at).chain([line.len()]).collect();
    if !line[..*cells.get(starts[0])?].bytes().all(|byte| byte == b' ') {
        return None;
    }
    out.push('|');
    for (index, column) in starts.iter().enumerate() {
        let start = *cells.get(*column)?;
        let end = starts.get(index + 1).map_or(Some(line.len()), |&next| cells.get(next).copied())?;
        if !line[start..end].ends_with(' ') && index + 1 < starts.len() {
            return None;
        }
        let cell = line[start..end].trim();
        if cell.is_empty() {
            return None;
        }
        let _ = write!(out, " {} |", cell.replace('|', "\\|"));
    }
    out.push('\n');
    Some(())
}

/// Replaces legacy math syntax with code-span placeholders. The offsets identify
/// the generated spans on the next parser pass even when the same text occurs
/// elsewhere in the original Markdown.
pub(super) fn legacy_math(source: &str, options: Options) -> (Cow<'_, str>, HashMap<usize, Formula>) {
    if !["{=tex}", r"\[", r"\("].iter().any(|&marker| source.contains(marker)) {
        return (Cow::Borrowed(source), HashMap::new());
    }

    let spans = source_spans(source, options);
    let delimited = delimited_math(source, &spans);
    let mut edits = Vec::new();
    let mut spans = spans.into_iter().peekable();
    for (range, block) in delimited {
        while spans.peek().is_some_and(|span| span.range.end <= range.start) {
            edits.extend(spans.next().and_then(|span| standalone_formula(source, span)));
        }
        let mut latex = String::new();
        let mut copied = range.start + 2;
        while spans.peek().is_some_and(|span| span.range.end <= range.end - 2) {
            let span = spans.next().unwrap();
            if let Some(formula) = span.formula {
                latex.push_str(&source[copied..span.range.start].replace(r"\^", "^"));
                latex.push_str(&formula.latex);
                copied = span.range.end;
            }
        }
        latex.push_str(&source[copied..range.end - 2].replace(r"\^", "^"));
        edits.push((range, Formula { latex, block }));
    }
    edits.extend(spans.filter_map(|span| standalone_formula(source, span)));

    if edits.is_empty() {
        return (Cow::Borrowed(source), HashMap::new());
    }
    let mut normalized = String::with_capacity(source.len());
    let mut math = HashMap::with_capacity(edits.len());
    let mut copied = 0;
    for (range, formula) in edits {
        if range.start < copied {
            continue;
        }
        if range.start == copied && copied > 0 {
            normalized.push(' ');
        }
        normalized.push_str(&source[copied..range.start]);
        math.insert(normalized.len(), formula);
        normalized.push_str("`equation`");
        copied = range.end;
    }
    normalized.push_str(&source[copied..]);
    (Cow::Owned(normalized), math)
}

fn source_spans(source: &str, options: Options) -> Vec<SourceSpan> {
    let mut spans = Vec::new();
    let mut code_block: Option<SourceSpan> = None;
    for (event, mut range) in Parser::new_ext(source, options).into_offset_iter() {
        match event {
            Event::Start(Tag::CodeBlock(kind)) => {
                let formula = match kind {
                    CodeBlockKind::Fenced(info) if info.trim() == "{=tex}" => {
                        Some(Formula { latex: String::new(), block: true })
                    }
                    _ => None,
                };
                code_block = Some(SourceSpan { range, formula });
            }
            Event::Text(text) => {
                if let Some(formula) = code_block.as_mut().and_then(|span| span.formula.as_mut()) {
                    formula.latex.push_str(&text);
                }
            }
            Event::End(TagEnd::CodeBlock) => spans.extend(code_block.take()),
            Event::Code(text) => {
                let formula = if source[range.end..].starts_with("{=tex}") {
                    range.end += "{=tex}".len();
                    Some(Formula { latex: text.into_string(), block: false })
                } else {
                    None
                };
                spans.push(SourceSpan { range, formula });
            }
            Event::Html(_) | Event::InlineHtml(_) | Event::InlineMath(_) | Event::DisplayMath(_) => {
                spans.push(SourceSpan { range, formula: None });
            }
            _ => {}
        }
    }
    spans
}

fn standalone_formula(source: &str, span: SourceSpan) -> Option<(Range<usize>, Formula)> {
    let mut range = span.range;
    let mut formula = span.formula?;
    // Pandoc can leave the single argument of an accent outside the raw span.
    if matches!(formula.latex.trim(), r"\hat" | r"\bar" | r"\vec" | r"\tilde")
        && let Some(letter) = source[range.end..].chars().next().filter(|c| c.is_alphanumeric())
    {
        formula.latex = format!("{}{{{letter}}}", formula.latex.trim());
        range.end += letter.len_utf8();
    }
    Some((range, formula))
}

fn delimited_math(source: &str, spans: &[SourceSpan]) -> Vec<(Range<usize>, bool)> {
    let bytes = source.as_bytes();
    let mut regions = Vec::new();
    let mut spans = spans.iter().peekable();
    let mut opener = None;
    let mut at = 0;
    while at + 1 < bytes.len() {
        if let Some(span) = spans.peek()
            && at >= span.range.start
        {
            at = at.max(span.range.end);
            spans.next();
            continue;
        }
        if bytes[at] != b'\\' {
            at += 1;
            continue;
        }
        match (bytes[at + 1], opener) {
            (b'[', None) => opener = Some((at, true)),
            (b'(', None) => opener = Some((at, false)),
            (b']', Some((start, true))) => {
                regions.push((start..at + 2, true));
                opener = None;
            }
            (b')', Some((start, false))) => {
                regions.push((start..at + 2, false));
                opener = None;
            }
            _ => {}
        }
        at += 2;
    }
    regions
}
