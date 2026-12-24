use std::num::NonZeroU32;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::Instant;

use llama_cpp_2::context::LlamaContext;
use llama_cpp_2::context::params::LlamaContextParams;
use llama_cpp_2::llama_backend::LlamaBackend;
use llama_cpp_2::llama_batch::LlamaBatch;
use llama_cpp_2::model::LlamaModel;
use llama_cpp_2::model::params::LlamaModelParams;
use llama_cpp_2::sampling::LlamaSampler;
use llama_cpp_2::token::LlamaToken;
use llama_cpp_2::{LlamaStateSeqFlags, SeqState};

use crate::reuse::{head_bytes, reusable_len};
use crate::{Completion, FilyError};

const CONTEXT_TOKENS: usize = 4096;
const BATCH_TOKENS: usize = 512;
const MAX_PROMPT_BYTES: usize = 128 * 1024;
const MAX_GENERATION_TOKENS: usize = 256;
static BACKEND: OnceLock<Result<LlamaBackend, String>> = OnceLock::new();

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
    pub fn load(path: String, prefer_gpu: bool, prefix: String) -> Result<Self, String> {
        // llama.cpp's CPU kernels are built for Armv8.2 dot-product instructions (GGML_CPU_ARM_ARCH in
        // .cargo/config.toml), about 4x faster than plain Armv8 on prompt reading. A processor
        // without them would stop on an illegal instruction, so it is refused before any llama.cpp code runs.
        #[cfg(target_arch = "aarch64")]
        if !std::arch::is_aarch64_feature_detected!("dotprod") {
            return Err("Fily needs a phone processor with Arm dot-product instructions (2018 or later).".into());
        }
        let (commands, incoming) = mpsc::sync_channel(1);
        let (started, status) = mpsc::sync_channel(1);
        let cancelled = Arc::new(AtomicBool::new(false));
        let signal = cancelled.clone();
        thread::Builder::new()
            .name("fily-inference".into())
            .spawn(move || run(path, prefer_gpu, prefix, incoming, started, signal))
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
    path: String,
    prefer_gpu: bool,
    stable_prefix: String,
    incoming: Receiver<Request>,
    started: SyncSender<Result<(), String>>,
    cancelled: Arc<AtomicBool>,
) {
    let backend = match BACKEND.get_or_init(|| LlamaBackend::init().map_err(|error| error.to_string())) {
        Ok(backend) => backend,
        Err(error) => {
            let _ = started.send(Err(error.clone()));
            return;
        }
    };
    let gpu = prefer_gpu && backend.supports_gpu_offload();
    if gpu && run_with_model(backend, &path, true, &stable_prefix, &incoming, &started, &cancelled).is_ok() {
        return;
    }
    if let Err(error) = run_with_model(backend, &path, false, &stable_prefix, &incoming, &started, &cancelled) {
        let _ = started.send(Err(error));
    }
}

/// Saved prompt text: its tokens and the sequence state right after they were decoded.
struct Saved {
    tokens: Vec<LlamaToken>,
    state: SeqState,
}

/// What the context's KV cache holds: the tokens at positions `0..tokens.len()`. Only the worker
/// thread touches it. A model reload or a GPU-to-CPU fallback starts a new worker, so it also
/// starts a new, empty cache.
struct Kv {
    tokens: Vec<LlamaToken>,
    /// The start every prompt shares, saved when the model loads.
    prefix: Option<Saved>,
    /// The latest prompt up to its state turn. A follow-up question about the same file on the same
    /// page starts with it, so only what comes after is read again.
    head: Option<Saved>,
}

fn run_with_model(
    backend: &LlamaBackend,
    path: &str,
    gpu: bool,
    stable_prefix: &str,
    incoming: &Receiver<Request>,
    started: &SyncSender<Result<(), String>>,
    cancelled: &AtomicBool,
) -> Result<(), String> {
    let params = LlamaModelParams::default().with_n_gpu_layers(if gpu { u32::MAX } else { 0 });
    let model = LlamaModel::load_from_file(backend, path, &params).map_err(|error| error.to_string())?;
    let threads = inference_threads();
    let params = LlamaContextParams::default()
        .with_n_ctx(NonZeroU32::new(CONTEXT_TOKENS as u32))
        .with_n_batch(BATCH_TOKENS as u32)
        .with_n_ubatch(BATCH_TOKENS as u32)
        .with_n_threads(threads)
        .with_n_threads_batch(threads);
    let mut context = model.new_context(backend, params).map_err(|error| error.to_string())?;
    let vocab = model.vocab();
    let prefix_tokens = vocab.tokenize(stable_prefix.as_bytes(), false, true);
    let mut kv = Kv { tokens: Vec::new(), prefix: None, head: None };
    if !prefix_tokens.is_empty() && prefix_tokens.len() < CONTEXT_TOKENS / 2 {
        decode(&mut context, &prefix_tokens, 0, cancelled).map_err(String::from)?;
        kv.tokens = prefix_tokens.clone();
        kv.prefix = context
            .state_seq_get(0, LlamaStateSeqFlags::empty())
            .ok()
            .map(|state| Saved { tokens: prefix_tokens, state });
    }
    if started.send(Ok(())).is_err() {
        return Ok(());
    }

    while let Ok(Request::Complete { prompt, grammar, max_tokens, answer }) = incoming.recv() {
        let result = serve(&model, &mut context, &mut kv, &prompt, &grammar, max_tokens, cancelled, gpu);
        let _ = answer.send(result);
    }
    Ok(())
}

/// Runs one request. A failure empties the cache (back to the saved prefix), so a partly
/// decoded prompt is never reused.
#[allow(clippy::too_many_arguments)]
fn serve(
    model: &LlamaModel,
    context: &mut LlamaContext<'_>,
    kv: &mut Kv,
    prompt: &str,
    grammar: &str,
    max_tokens: usize,
    cancelled: &AtomicBool,
    gpu: bool,
) -> Result<Completion, FilyError> {
    let result = generate(model, context, kv, prompt, grammar, max_tokens, cancelled, gpu);
    if result.is_err() {
        reset(context, kv);
    }
    result
}

/// Empties the cache, then restores the saved prefix when that works.
fn reset(context: &mut LlamaContext<'_>, kv: &mut Kv) {
    kv.tokens = restore(context, kv.prefix.as_ref());
}

/// Replaces the context's content with `saved`. Returns the tokens it now holds, none if that failed.
fn restore(context: &mut LlamaContext<'_>, saved: Option<&Saved>) -> Vec<LlamaToken> {
    context.clear_kv_cache();
    match saved {
        Some(saved) if context.state_seq_set(&saved.state, 0).is_ok() => saved.tokens.clone(),
        Some(_) => {
            // A failed restore may have written part of the state.
            context.clear_kv_cache();
            Vec::new()
        }
        None => Vec::new(),
    }
}

/// Leaves the context holding the longest reusable head of `tokens` and nothing more. Returns how
/// many leading tokens of `tokens` are already in the context.
fn prepare(context: &mut LlamaContext<'_>, kv: &mut Kv, tokens: &[LlamaToken]) -> usize {
    let reuse = reusable_len(&kv.tokens, tokens);
    if reuse == kv.tokens.len() {
        return reuse;
    }
    if context.kv_cache_seq_rm(0, Some(reuse as u32), None).is_ok() {
        kv.tokens.truncate(reuse);
        return reuse;
    }
    // Some layers (recurrent state) cannot drop a tail. Start again from the longest saved text this
    // prompt begins with, otherwise from an empty cache.
    if let Some(head) = kv.head.as_ref().filter(|head| reusable_len(&head.tokens, tokens) == head.tokens.len()) {
        kv.tokens = restore(context, Some(head));
        if !kv.tokens.is_empty() {
            return kv.tokens.len();
        }
    }
    reset(context, kv);
    let head = reusable_len(&kv.tokens, tokens);
    if head < kv.tokens.len() {
        context.clear_kv_cache();
        kv.tokens.clear();
        return 0;
    }
    head
}

fn decode(context: &mut LlamaContext<'_>, tokens: &[LlamaToken], start: usize, cancelled: &AtomicBool) -> Result<(), FilyError> {
    let mut batch = LlamaBatch::new(BATCH_TOKENS, 1);
    for (offset, chunk) in tokens.chunks(BATCH_TOKENS).enumerate() {
        if cancelled.load(Ordering::Acquire) {
            return Err(FilyError::Cancelled);
        }
        batch.clear();
        let position = offset * BATCH_TOKENS;
        for (index, token) in chunk.iter().enumerate() {
            let at = position + index;
            batch.add(*token, (start + at) as i32, &[0], at + 1 == tokens.len()).map_err(|error| error.to_string())?;
        }
        context.decode(&mut batch).map_err(|error| error.to_string())?;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn generate(
    model: &LlamaModel,
    context: &mut LlamaContext<'_>,
    kv: &mut Kv,
    prompt: &str,
    grammar: &str,
    max_tokens: usize,
    cancelled: &AtomicBool,
    gpu: bool,
) -> Result<Completion, FilyError> {
    let start = Instant::now();
    let vocab = model.vocab();
    let tokens = vocab.tokenize(prompt.as_bytes(), false, true);
    if tokens.is_empty() || tokens.len() + max_tokens > CONTEXT_TOKENS {
        return Err(FilyError::Limit("Fily's 4096-token context is full".into()));
    }

    let reused = prepare(context, kv, &tokens);
    let fresh = &tokens[reused..];
    let prefill_start = Instant::now();
    // Read up to the end of the state turn, save that, then read the rest.
    let head = head_bytes(prompt).map_or(0, |end| {
        let head = vocab.tokenize(&prompt.as_bytes()[..end], false, true);
        if tokens.len() > head.len() && tokens.starts_with(&head) { head.len() } else { 0 }
    });
    if head > reused {
        decode(context, &tokens[reused..head], reused, cancelled)?;
        kv.tokens.extend_from_slice(&tokens[reused..head]);
        kv.head = context
            .state_seq_get(0, LlamaStateSeqFlags::empty())
            .ok()
            .map(|state| Saved { tokens: tokens[..head].to_vec(), state });
    }
    let read = head.max(reused);
    decode(context, &tokens[read..], read, cancelled)?;
    kv.tokens.extend_from_slice(&tokens[read..]);
    let prefill_ms = prefill_start.elapsed().as_millis() as u64;

    let mut sampler = if grammar.is_empty() {
        LlamaSampler::greedy()
    } else {
        let grammar = LlamaSampler::grammar(model, grammar, "root").map_err(|error| error.to_string())?;
        LlamaSampler::chain_simple([grammar, LlamaSampler::greedy()])
    };
    let mut generated = Vec::new();
    let mut bytes = Vec::new();
    let mut first_token_ms = 0;
    let mut next = LlamaBatch::new(1, 1);
    for index in 0..max_tokens {
        if cancelled.load(Ordering::Acquire) {
            return Err(FilyError::Cancelled);
        }
        let token = sampler.sample(context, -1);
        if vocab.is_eog(token) {
            break;
        }
        if index == 0 {
            first_token_ms = start.elapsed().as_millis() as u64;
        }
        bytes.extend(vocab.token_to_piece(token, false, None));
        generated.push(token);
        // A whole object ends the answer. A bare number does not: a thought may begin with one.
        if !grammar.is_empty() && serde_json::from_slice::<serde_json::Map<String, serde_json::Value>>(&bytes).is_ok() {
            break;
        }
        next.clear();
        next.add(token, (tokens.len() + index) as i32, &[0], true).map_err(|error| error.to_string())?;
        context.decode(&mut next).map_err(|error| error.to_string())?;
        kv.tokens.push(token);
    }
    Ok(Completion {
        text: String::from_utf8_lossy(&bytes).trim().to_owned(),
        tokens: generated.len() as u32,
        first_token_ms,
        elapsed_ms: start.elapsed().as_millis() as u64,
        gpu,
        prefill_tokens: fresh.len() as u32,
        reused_tokens: reused as u32,
        prefill_ms,
    })
}

/// The number of threads for prompt and token decoding: one per performance core, from 2 to 4.
///
/// Phones mix fast and slow cores. A thread on a slow core holds back every step that waits for it,
/// so the fast cores alone decode faster than all cores together. A core counts as fast when its
/// top clock is at least 80% of the fastest core's. When the clocks cannot be read, this uses up to
/// 4 of the available cores.
fn inference_threads() -> i32 {
    let available = thread::available_parallelism().map_or(4, |count| count.get());
    let clocks: Vec<u64> = (0..available.max(8))
        .filter_map(|cpu| {
            std::fs::read_to_string(format!("/sys/devices/system/cpu/cpu{cpu}/cpufreq/cpuinfo_max_freq")).ok()?.trim().parse().ok()
        })
        .collect();
    let fast = performance_cores(&clocks).unwrap_or(available);
    fast.min(available).clamp(2, 4) as i32
}

/// How many of `clocks` run at 80% or more of the highest, or `None` if no clock was read.
fn performance_cores(clocks: &[u64]) -> Option<usize> {
    let top = *clocks.iter().max()?;
    if top == 0 {
        return None;
    }
    Some(clocks.iter().filter(|&&clock| clock * 5 >= top * 4).count())
}
