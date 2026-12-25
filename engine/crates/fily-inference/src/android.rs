use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Instant;

use ml2_decoder::{CpuSelection, Model, RequestContext, RequestVocabulary, SavedPrefix, SessionLimits};

use crate::grammar::{Grammar, State};
use crate::{Completion, FilyError};

const CONTEXT_TOKENS: usize = 4096;
/// Prompt tokens read at once. A cancel waits for one batch.
const BATCH_TOKENS: usize = 48;
/// Memory left free for the rest of the phone.
const RESERVE_BYTES: u64 = 512 << 20;
/// How much of the model file is read at a time when it does not fit in memory.
const TILE_BYTES: usize = 1 << 20;
const MAX_PROMPT_BYTES: usize = 128 * 1024;
const MAX_GENERATION_TOKENS: usize = 256;
const TURN_START: &str = "<|im_start|>";
const TURN_END: &str = "<|im_end|>";

enum Request {
    Complete {
        prompt: String,
        grammar: String,
        max_tokens: usize,
        answer: SyncSender<Result<Completion, FilyError>>,
    },
}

pub struct FilyEngine {
    worker: SyncSender<Request>,
    cancelled: Arc<AtomicBool>,
    lane: Mutex<()>,
}

impl FilyEngine {
    pub fn load(path: String, prefix: String) -> Result<Self, String> {
        // ML2 also runs without dot-product instructions, but then a prompt takes too long to read.
        if !std::arch::is_aarch64_feature_detected!("dotprod") {
            return Err("Fily needs a phone processor with Arm dot-product instructions (2018 or later).".into());
        }
        let (commands, incoming) = mpsc::sync_channel(1);
        let (started, status) = mpsc::sync_channel(1);
        let cancelled = Arc::new(AtomicBool::new(false));
        let signal = cancelled.clone();
        thread::Builder::new()
            .name("fily-inference".into())
            .spawn(move || run(&path, &prefix, &incoming, &started, &signal))
            .map_err(|error| error.to_string())?;
        status.recv().map_err(|_| "Fily worker stopped during model load")??;
        Ok(Self { worker: commands, cancelled, lane: Mutex::new(()) })
    }

    pub fn complete(&self, prompt: String, grammar: String, max_tokens: u32) -> Result<Completion, FilyError> {
        let _serial = self.lane.lock().map_err(|_| FilyError::Backend("Fily worker is unavailable".into()))?;
        if prompt.len() > MAX_PROMPT_BYTES || grammar.len() > MAX_PROMPT_BYTES {
            return Err(FilyError::Limit("The Fily prompt exceeds its input limit".into()));
        }
        // The flag is cleared after a request, not before it, so a cancel that lands while this
        // request is being handed to the worker still stops it.
        let result = self.run(prompt, grammar, max_tokens);
        self.cancelled.store(false, Ordering::Release);
        result
    }

    fn run(&self, prompt: String, grammar: String, max_tokens: u32) -> Result<Completion, FilyError> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err(FilyError::Cancelled);
        }
        let (answer, result) = mpsc::sync_channel(1);
        self.worker
            .send(Request::Complete {
                prompt,
                grammar,
                max_tokens: (max_tokens as usize).clamp(1, MAX_GENERATION_TOKENS),
                answer,
            })
            .map_err(|_| FilyError::Backend("Fily worker stopped".into()))?;
        result.recv().map_err(|_| FilyError::Backend("Fily worker stopped during inference".into()))?
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
    }
}

impl Drop for FilyEngine {
    fn drop(&mut self) {
        self.cancel();
        // The last sender is dropped after this method. The worker then releases its model.
    }
}

fn run(
    path: &str,
    stable_prefix: &str,
    incoming: &Receiver<Request>,
    started: &SyncSender<Result<(), String>>,
    cancelled: &AtomicBool,
) {
    let mut worker = match Worker::open(path, stable_prefix, cancelled) {
        Ok(worker) => worker,
        Err(error) => {
            let _ = started.send(Err(error.into()));
            return;
        }
    };
    if started.send(Ok(())).is_err() {
        return;
    }
    while let Ok(Request::Complete { prompt, grammar, max_tokens, answer }) = incoming.recv() {
        let _ = answer.send(worker.complete(&prompt, &grammar, max_tokens, cancelled));
    }
}

/// The model and what it has already read. Only the worker thread touches it.
struct Worker {
    model: Model,
    vocabulary: RequestVocabulary,
    /// The tokens for [TURN_START] and [TURN_END].
    turn: [usize; 2],
    threads: usize,
    /// The text of the last request, prompt and answer. The next prompt keeps the start it shares with it.
    read: Option<SavedPrefix>,
}

impl Worker {
    fn open(path: &str, stable_prefix: &str, cancelled: &AtomicBool) -> Result<Self, FilyError> {
        // One thread for each fast core. A slow core would hold back every step.
        let mut settings = CpuSelection::automatic().settings();
        let threads = settings.threads;
        settings.decode_split = true;
        settings.multi_token_kernel = true;
        let limits = SessionLimits { context: CONTEXT_TOKENS, batch: BATCH_TOKENS, reserve: RESERVE_BYTES };
        let model = Model::open_for_session_with_limits(Path::new(path), TILE_BYTES, settings, limits, false, cancelled)?;
        if model.request_context_limit() < CONTEXT_TOKENS {
            return Err(FilyError::Backend("This model's context is too short for Fily".into()));
        }
        let vocabulary = model.request_vocabulary()?;
        let first = |tokens: Vec<usize>| tokens.first().copied().ok_or_else(|| "This model has no chat format".to_owned());
        let turn = [first(vocabulary.turn_tokens("x", false)?)?, first(vocabulary.close_turn_tokens()?)?];
        let mut worker = Self { model, vocabulary, turn, threads, read: None };
        // Read the start every prompt shares now, so the first question waits less.
        let tokens = worker.tokenize(stable_prefix)?;
        if !tokens.is_empty() && tokens.len() < CONTEXT_TOKENS / 2 {
            worker.request(&tokens, cancelled, |_, _| Ok(()))?;
        }
        Ok(worker)
    }

    /// The tokens of a prompt whose turn markers are written as text. Nothing is added to it.
    fn tokenize(&self, prompt: &str) -> Result<Vec<i32>, FilyError> {
        let mut tokens = Vec::new();
        let mut rest = prompt;
        while !rest.is_empty() {
            let marker = [TURN_START, TURN_END]
                .into_iter()
                .zip(self.turn)
                .filter_map(|(marker, token)| Some((rest.find(marker)?, marker.len(), token)))
                .min();
            let (text, next, token) = match marker {
                Some((at, length, token)) => (&rest[..at], &rest[at + length..], Some(token)),
                None => (rest, "", None),
            };
            if !text.is_empty() {
                let part = self.vocabulary.tokenize(text, usize::MAX)?;
                // ML2 opens every text with this token. Fily was trained without it.
                let opening = usize::from(self.vocabulary.bos().is_some_and(|bos| part.first() == Some(&bos)));
                tokens.extend_from_slice(&part[opening..]);
            }
            tokens.extend(token);
            rest = next;
        }
        tokens
            .into_iter()
            .map(|token| i32::try_from(token).map_err(|_| FilyError::Backend("Unexpected token".into())))
            .collect()
    }

    /// Reads `tokens` and hands the context to `then` with how many of them were already read.
    /// Afterwards it keeps what was read, also when `then` failed or was cancelled.
    fn request<T>(
        &mut self,
        tokens: &[i32],
        cancelled: &AtomicBool,
        then: impl FnOnce(&mut RequestContext<'_>, usize) -> Result<T, FilyError>,
    ) -> Result<T, FilyError> {
        let read = self.read.take();
        let shared = read.as_ref().map_or(0, |read| read.reusable(tokens, CONTEXT_TOKENS));
        self.model.expect_prompt(tokens.len() - shared);
        let mut context = self
            .model
            .open_request_cancellable(CONTEXT_TOKENS, BATCH_TOKENS, self.threads, RESERVE_BYTES, cancelled)
            .map_err(|error| if cancelled.load(Ordering::Acquire) { FilyError::Cancelled } else { error.into() })?;
        context.record_prefix();
        let reused = read.map_or(0, |read| context.resume(read, tokens));
        let result = decode(&mut context, tokens, reused, cancelled).and_then(|()| then(&mut context, reused));
        self.read = context.into_prefix();
        result
    }

    fn complete(&mut self, prompt: &str, grammar: &str, max_tokens: usize, cancelled: &AtomicBool) -> Result<Completion, FilyError> {
        let start = Instant::now();
        let grammar = if grammar.is_empty() { None } else { Some(Grammar::parse(grammar)?) };
        let tokens = self.tokenize(prompt)?;
        if tokens.is_empty() || tokens.len() + max_tokens > CONTEXT_TOKENS {
            return Err(FilyError::Limit("Fily's 4096-token context is full".into()));
        }
        // The context borrows the model, so the vocabulary is taken separately.
        let vocabulary = self.model.request_vocabulary()?;
        let prefill_start = Instant::now();
        self.request(&tokens, cancelled, |context, reused| {
            let prefill_ms = prefill_start.elapsed().as_millis() as u64;
            let mut state = grammar.as_ref().map(Grammar::start);
            let mut bytes = Vec::new();
            let mut generated = 0;
            let mut first_token_ms = 0;
            while generated < max_tokens {
                if cancelled.load(Ordering::Acquire) {
                    return Err(FilyError::Cancelled);
                }
                let limit = grammar.as_ref().zip(state.as_ref());
                let token = choose(context.logits()?, &vocabulary, limit)?;
                if vocabulary.is_end(token) {
                    break;
                }
                if generated == 0 {
                    first_token_ms = start.elapsed().as_millis() as u64;
                }
                let piece = vocabulary.piece(token).unwrap_or_default();
                bytes.extend_from_slice(piece);
                generated += 1;
                if let Some((grammar, before)) = limit {
                    let after = grammar.advance(before, piece).ok_or_else(|| "The answer left its format".to_owned())?;
                    if after.finished() {
                        break;
                    }
                    state = Some(after);
                }
                if generated < max_tokens {
                    context.evaluate(&[token as i32])?;
                }
            }
            Ok(Completion {
                text: String::from_utf8_lossy(&bytes).trim().to_owned(),
                tokens: generated as u32,
                first_token_ms,
                elapsed_ms: start.elapsed().as_millis() as u64,
                prefill_tokens: (tokens.len() - reused) as u32,
                reused_tokens: reused as u32,
                prefill_ms,
            })
        })
    }
}

/// Reads `tokens` from position `start`.
fn decode(context: &mut RequestContext<'_>, tokens: &[i32], start: usize, cancelled: &AtomicBool) -> Result<(), FilyError> {
    let mut at = start;
    while at < tokens.len() {
        if cancelled.load(Ordering::Acquire) {
            return Err(FilyError::Cancelled);
        }
        let end = context.chunk_end((at + BATCH_TOKENS).min(tokens.len()));
        if end < tokens.len() {
            context.append_prefix(&tokens[at..end])?;
        } else {
            context.evaluate(&tokens[at..end])?;
        }
        at = end;
    }
    Ok(())
}

/// The highest-scored token that fits the grammar, the lowest one on a tie. Only a token that beats
/// the best one so far is checked against the grammar, so few of them are.
fn choose(scores: &[f32], vocabulary: &RequestVocabulary, limit: Option<(&Grammar, &State)>) -> Result<usize, FilyError> {
    let fits = |token: usize| {
        let Some((grammar, state)) = limit else { return true };
        if vocabulary.is_end(token) {
            return state.complete();
        }
        // Control tokens have no text. They would fit anywhere and never end the answer.
        vocabulary.piece(token).is_some_and(|piece| !piece.is_empty() && grammar.advance(state, piece).is_some())
    };
    let mut best = None;
    let mut top = f32::NEG_INFINITY;
    for (token, &score) in scores.iter().enumerate() {
        if score.is_nan() {
            return Err(FilyError::Backend("Fily's model gave an invalid score".into()));
        }
        if score > top && fits(token) {
            (best, top) = (Some(token), score);
        }
    }
    best.ok_or_else(|| FilyError::Backend("No token fits the answer format".into()))
}
