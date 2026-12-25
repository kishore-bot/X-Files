//! Limits an answer to a grammar. Reads the part of llama.cpp's GBNF notation that the app writes
//! (see FilyGrammar.kt): quoted ASCII text, `[...]` classes, `( | )`, `* + ?` and named rules.
//! Anything else is an error, so a grammar is never applied only in part. Pure, so it is tested
//! without a model.

use std::collections::HashMap;

/// Deeper nesting than this is not followed. It also stops a rule that begins with itself.
const MAX_DEPTH: usize = 256;

#[derive(Clone, Copy, Debug, PartialEq)]
enum Item {
    /// One character: a bit for each ASCII one, and whether any other character fits.
    Char { ascii: u128, other: bool },
    Rule(usize),
    End,
}

/// A parsed grammar. Rule 0 is `root`.
#[derive(Debug)]
pub struct Grammar {
    /// The alternatives of all rules, one after the other, each closed by [Item::End].
    items: Vec<Item>,
    /// Where each rule's alternatives start in `items`.
    rules: Vec<Vec<usize>>,
}

impl Grammar {
    pub fn parse(text: &str) -> Result<Self, String> {
        let mut parser = Parser { text: text.as_bytes(), at: 0, names: HashMap::new(), rules: Vec::new() };
        let root = parser.rule_id("root");
        debug_assert_eq!(root, 0);
        parser.grammar()?;
        let mut grammar = Self { items: Vec::new(), rules: Vec::new() };
        for (id, rule) in parser.rules.into_iter().enumerate() {
            let Some(alternatives) = rule else {
                let name = parser.names.iter().find(|entry| *entry.1 == id).map_or("?", |entry| entry.0.as_str());
                return Err(format!("grammar rule {name} is not defined"));
            };
            let mut starts = Vec::new();
            for alternative in alternatives {
                starts.push(grammar.items.len());
                grammar.items.extend(alternative);
                grammar.items.push(Item::End);
            }
            grammar.rules.push(starts);
        }
        Ok(grammar)
    }

    /// The state before the first byte of an answer.
    pub fn start(&self) -> State {
        let begin = self.rules[0].iter().map(|&at| vec![at]).collect();
        State { stacks: self.settle(begin), rest: 0, low: 0, high: 0 }
    }

    /// The state after `bytes`, or `None` when they do not fit. `bytes` may end inside a character.
    pub fn advance(&self, state: &State, bytes: &[u8]) -> Option<State> {
        let mut state = state.clone();
        for &byte in bytes {
            if state.rest > 0 {
                // The first byte of this character has already matched.
                if !(state.low..=state.high).contains(&byte) {
                    return None;
                }
                (state.rest, state.low, state.high) = (state.rest - 1, 0x80, 0xBF);
                continue;
            }
            (state.rest, state.low, state.high) = match byte {
                0..=0x7F => (0, 0, 0),
                0xC2..=0xDF => (1, 0x80, 0xBF),
                0xE0 => (2, 0xA0, 0xBF),
                0xED => (2, 0x80, 0x9F),
                0xE1..=0xEF => (2, 0x80, 0xBF),
                0xF0 => (3, 0x90, 0xBF),
                0xF1..=0xF3 => (3, 0x80, 0xBF),
                0xF4 => (3, 0x80, 0x8F),
                _ => return None,
            };
            let mut next = Vec::new();
            for mut stack in state.stacks {
                let Some(at) = stack.pop() else { continue };
                let Item::Char { ascii, other } = self.items[at] else { continue };
                if if byte < 0x80 { ascii >> byte & 1 == 1 } else { other } {
                    stack.push(at + 1);
                    next.push(stack);
                }
            }
            state.stacks = self.settle(next);
            if state.stacks.is_empty() {
                return None;
            }
        }
        Some(state)
    }

    /// Follows rules and ends until every stack is empty or has a character on top.
    fn settle(&self, mut open: Vec<Vec<usize>>) -> Vec<Vec<usize>> {
        let mut settled = Vec::new();
        // Each stack is followed once, so a repeat of something empty ends.
        let mut seen: Vec<Vec<usize>> = Vec::new();
        while let Some(mut stack) = open.pop() {
            if seen.contains(&stack) {
                continue;
            }
            seen.push(stack.clone());
            let Some(&at) = stack.last() else {
                settled.push(stack);
                continue;
            };
            match self.items[at] {
                Item::Char { .. } => settled.push(stack),
                Item::End => {
                    stack.pop();
                    open.push(stack);
                }
                Item::Rule(rule) => {
                    stack.pop();
                    // A rule in last place leaves nothing to come back to, so repeats do not grow the stack.
                    if self.items[at + 1] != Item::End {
                        stack.push(at + 1);
                    }
                    if stack.len() < MAX_DEPTH {
                        for &start in &self.rules[rule] {
                            let mut branch = stack.clone();
                            branch.push(start);
                            open.push(branch);
                        }
                    }
                }
            }
        }
        settled
    }
}

/// How far an answer has come: every way to read it so far, as stacks of positions in the grammar.
#[derive(Clone, Debug)]
pub struct State {
    stacks: Vec<Vec<usize>>,
    /// Bytes missing from the current character, and the range of the next one.
    rest: u8,
    low: u8,
    high: u8,
}

impl State {
    /// The answer may stop here.
    pub fn complete(&self) -> bool {
        self.rest == 0 && self.stacks.iter().any(Vec::is_empty)
    }

    /// Nothing can follow.
    pub fn finished(&self) -> bool {
        self.rest == 0 && self.stacks.iter().all(Vec::is_empty)
    }
}

type Alternatives = Vec<Vec<Item>>;

struct Parser<'a> {
    text: &'a [u8],
    at: usize,
    names: HashMap<String, usize>,
    rules: Vec<Option<Alternatives>>,
}

impl Parser<'_> {
    fn peek(&self) -> Option<u8> {
        self.text.get(self.at).copied()
    }

    fn error<T>(&self, detail: &str) -> Result<T, String> {
        Err(format!("grammar byte {}: {detail}", self.at))
    }

    fn space(&mut self, lines: bool) {
        while let Some(byte) = self.peek() {
            match byte {
                b' ' | b'\t' => self.at += 1,
                b'\r' | b'\n' if lines => self.at += 1,
                _ => break,
            }
        }
    }

    fn name(&mut self) -> Option<String> {
        let start = self.at;
        while self.peek().is_some_and(|byte| byte.is_ascii_alphanumeric() || byte == b'-' || byte == b'_') {
            self.at += 1;
        }
        (self.at > start).then(|| String::from_utf8_lossy(&self.text[start..self.at]).into_owned())
    }

    fn rule_id(&mut self, name: &str) -> usize {
        if let Some(&id) = self.names.get(name) {
            return id;
        }
        self.rules.push(None);
        self.names.insert(name.to_owned(), self.rules.len() - 1);
        self.rules.len() - 1
    }

    fn unnamed(&mut self, alternatives: Alternatives) -> Item {
        self.rules.push(Some(alternatives));
        Item::Rule(self.rules.len() - 1)
    }

    fn grammar(&mut self) -> Result<(), String> {
        self.space(true);
        while self.peek().is_some() {
            let Some(name) = self.name() else { return self.error("expected a rule name") };
            self.space(false);
            if !self.text[self.at..].starts_with(b"::=") {
                return self.error("expected ::=");
            }
            self.at += 3;
            let alternatives = self.alternatives(false)?;
            if !matches!(self.peek(), None | Some(b'\r' | b'\n')) {
                return self.error("expected the end of the rule");
            }
            let id = self.rule_id(&name);
            if self.rules[id].replace(alternatives).is_some() {
                return self.error("this rule is defined twice");
            }
            self.space(true);
        }
        Ok(())
    }

    fn alternatives(&mut self, group: bool) -> Result<Alternatives, String> {
        let mut all = vec![self.sequence(group)?];
        while self.peek() == Some(b'|') {
            self.at += 1;
            all.push(self.sequence(group)?);
        }
        Ok(all)
    }

    fn sequence(&mut self, group: bool) -> Result<Vec<Item>, String> {
        let mut items = Vec::new();
        loop {
            self.space(group);
            let first = items.len();
            match self.peek() {
                Some(b'"') => self.literal(&mut items)?,
                Some(b'[') => items.push(self.class()?),
                Some(b'(') => {
                    self.at += 1;
                    let alternatives = self.alternatives(true)?;
                    if self.peek() != Some(b')') {
                        return self.error("expected )");
                    }
                    self.at += 1;
                    items.push(self.unnamed(alternatives));
                }
                Some(byte) if byte.is_ascii_alphanumeric() => {
                    let name = self.name().unwrap_or_default();
                    items.push(Item::Rule(self.rule_id(&name)));
                }
                _ => return Ok(items),
            }
            let Some(repeat @ (b'*' | b'+' | b'?')) = self.peek() else { continue };
            self.at += 1;
            let once = items.split_off(first);
            if repeat == b'+' {
                items.extend_from_slice(&once);
            }
            // `x*` is a rule that is either x followed by itself, or nothing.
            let item = if repeat == b'?' {
                self.unnamed(vec![once, Vec::new()])
            } else {
                let again = Item::Rule(self.rules.len());
                let more = once.iter().copied().chain([again]).collect();
                self.unnamed(vec![more, Vec::new()])
            };
            items.push(item);
        }
    }

    fn literal(&mut self, items: &mut Vec<Item>) -> Result<(), String> {
        self.at += 1;
        while self.peek() != Some(b'"') {
            let byte = self.character()?;
            items.push(Item::Char { ascii: 1 << byte, other: false });
        }
        self.at += 1;
        Ok(())
    }

    fn class(&mut self) -> Result<Item, String> {
        self.at += 1;
        let negated = self.peek() == Some(b'^');
        self.at += usize::from(negated);
        let mut ascii = 0u128;
        while self.peek() != Some(b']') {
            let low = self.character()?;
            let mut high = low;
            if self.peek() == Some(b'-') && self.text.get(self.at + 1).is_some_and(|&byte| byte != b']') {
                self.at += 1;
                high = self.character()?;
            }
            for byte in low..=high {
                ascii |= 1 << byte;
            }
        }
        self.at += 1;
        Ok(Item::Char { ascii: if negated { !ascii } else { ascii }, other: negated })
    }

    /// One ASCII character of a literal or a class, with its escape resolved.
    fn character(&mut self) -> Result<u8, String> {
        let Some(byte) = self.peek() else { return self.error("unexpected end") };
        self.at += 1;
        let value = if byte != b'\\' {
            byte
        } else {
            let Some(escape) = self.peek() else { return self.error("unexpected end") };
            self.at += 1;
            match escape {
                b'n' => b'\n',
                b'r' => b'\r',
                b't' => b'\t',
                b'"' | b'\\' | b'[' | b']' => escape,
                b'x' => {
                    let digits = self.text.get(self.at..self.at + 2).and_then(|hex| std::str::from_utf8(hex).ok());
                    let Some(value) = digits.and_then(|hex| u8::from_str_radix(hex, 16).ok()) else {
                        return self.error("expected two hex digits");
                    };
                    self.at += 2;
                    value
                }
                _ => return self.error("unknown escape"),
            }
        };
        if value.is_ascii() { Ok(value) } else { self.error("only ASCII characters are supported") }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What FilyGrammar.forTools writes for two tools.
    const FILY: &str = r#"root ::= "{\"kind\":" ( tool | reply | clarify ) "}"
tool ::= "\"tool\",\"name\":" name ",\"arguments\":" object
name ::= "\"openFile\"" | "\"nextPage\""
reply ::= "\"reply\",\"text\":" string ",\"citations\":" strings
clarify ::= "\"clarify\",\"text\":" string
object ::= "{" ( pair ( "," pair )* )? "}"
pair ::= string ":" value
value ::= object | array | string | number | "true" | "false" | "null"
array ::= "[" ( value ( "," value )* )? "]"
strings ::= "[" ( string ( "," string )* )? "]"
string ::= "\"" ( [^"\\\x00-\x1F] | "\\" ( ["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] ) )* "\""
number ::= "-"? [0-9]+ ( "." [0-9]+ )? ( [eE] [-+]? [0-9]+ )?
"#;

    fn read(grammar: &Grammar, text: &[u8]) -> Option<State> {
        grammar.advance(&grammar.start(), text)
    }

    fn whole(grammar: &Grammar, text: &str) -> bool {
        read(grammar, text.as_bytes()).is_some_and(|state| state.complete() && state.finished())
    }

    #[test]
    fn accepts_the_three_answer_shapes() {
        let grammar = Grammar::parse(FILY).unwrap();
        for text in [
            r#"{"kind":"reply","text":"Due 5 May.","citations":[]}"#,
            r#"{"kind":"reply","text":"","citations":["d1","d2"]}"#,
            r#"{"kind":"clarify","text":"Which \"file\"?\n\u00e9 é 日本 😀"}"#,
            r#"{"kind":"tool","name":"nextPage","arguments":{}}"#,
            r#"{"kind":"tool","name":"openFile","arguments":{"id":"d1","n":-1.5e+3,"x":[true,null,{"a":[[]]}]}}"#,
        ] {
            assert!(whole(&grammar, text), "{text}");
        }
    }

    #[test]
    fn refuses_anything_else_at_the_first_wrong_byte() {
        let grammar = Grammar::parse(FILY).unwrap();
        for text in [
            r#"{"kind":"tool","name":"d"#,
            r#"{ "#,
            "S",
            r#"{"kind":"reply","text":"a","citations":[1"#,
            "{\"kind\":\"clarify\",\"text\":\"a\n",
            r#"{"kind":"clarify","text":"\q"#,
            r#"{"kind":"clarify","text":"a"}}"#,
        ] {
            assert!(read(&grammar, text.as_bytes()).is_none(), "{text}");
            assert!(read(&grammar, &text.as_bytes()[..text.len() - 1]).is_some(), "{text}");
        }
    }

    #[test]
    fn an_answer_is_complete_only_at_its_end() {
        let grammar = Grammar::parse(FILY).unwrap();
        let text = br#"{"kind":"clarify","text":"a"}"#;
        for end in 0..text.len() {
            let state = read(&grammar, &text[..end]).unwrap();
            assert!(!state.complete() && !state.finished());
        }
    }

    #[test]
    fn a_character_may_be_split_but_must_be_valid() {
        let grammar = Grammar::parse(FILY).unwrap();
        let mut state = read(&grammar, br#"{"kind":"clarify","text":""#).unwrap();
        for byte in "é日😀".bytes() {
            state = grammar.advance(&state, &[byte]).unwrap();
        }
        assert!(grammar.advance(&state, b"\"}").unwrap().finished());
        let open = grammar.advance(&state, &[0xE6]).unwrap();
        assert!(grammar.advance(&open, b"\"").is_none());
        for bad in [&[0x80][..], &[0xC0, 0x80], &[0xE0, 0x80], &[0xED, 0xA0], &[0xF4, 0x90], &[0xFF]] {
            assert!(grammar.advance(&state, bad).is_none(), "{bad:x?}");
        }
    }

    #[test]
    fn a_thought_may_come_before_the_answer() {
        let first = r#"root ::= [^<]+ "</think>\n\n{\"kind\":" ( reply | clarify ) "}""#;
        let grammar = Grammar::parse(&format!("{first}\n{}", FILY.split_once('\n').unwrap().1)).unwrap();
        assert!(whole(&grammar, "12 + 30 é = 42.</think>\n\n{\"kind\":\"clarify\",\"text\":\"a\"}"));
        assert!(read(&grammar, b"</think>").is_none());
        assert!(read(&grammar, b"a</b").is_none());
    }

    #[test]
    fn an_optional_end_can_stop_or_go_on() {
        let grammar = Grammar::parse(r#"root ::= "-"? [0-9]+ [a-c-]*"#).unwrap();
        for text in ["1", "-12", "7ab-"] {
            let state = read(&grammar, text.as_bytes()).unwrap();
            assert!(state.complete() && !state.finished(), "{text}");
        }
        assert!(!read(&grammar, b"-").unwrap().complete());
        assert!(read(&grammar, b"1d").is_none());
    }

    #[test]
    fn long_text_and_self_reference_stay_bounded() {
        let grammar = Grammar::parse(FILY).unwrap();
        let text = format!(r#"{{"kind":"clarify","text":"{}"#, "word ".repeat(2000));
        assert!(read(&grammar, text.as_bytes()).unwrap().stacks.len() < 8);
        let left = Grammar::parse("root ::= root \"a\" | \"b\"").unwrap();
        assert!(read(&left, b"ba").is_some());
        let nothing = Grammar::parse("root ::= ( \"a\"? )* \"b\"").unwrap();
        assert!(read(&nothing, b"aab").unwrap().finished());
    }

    #[test]
    fn unsupported_notation_is_an_error() {
        for text in ["", "root ::= other", "root ::= \"é\"", "root ::= \"a", "root ::= [a", "root ::= (\"a\"", "root ::= \"a\"{2}",
            "root ::= .", "root = \"a\"", "root ::= \"a\"\nroot ::= \"b\"", "root ::= \"\\q\""]
        {
            assert!(Grammar::parse(text).is_err(), "{text}");
        }
    }
}
