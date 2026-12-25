package com.xfiles.documentengine

import com.xfiles.engine.ffi.FilyModel
import com.xfiles.engine.ffi.ReadException
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FilyGeneration(
    val text: String,
    val tokens: Int,
    val firstTokenMs: Long,
    val elapsedMs: Long,
    /** Prompt tokens decoded for this request (prefill); [reusedTokens] were kept from the previous one. */
    val prefillTokens: Int = 0,
    val reusedTokens: Int = 0,
    val prefillMs: Long = 0,
)

/** One Fily model at a time, used by one request at a time. */
class FilyInference : AutoCloseable {
    private val lane = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var model: FilyModel? = null
    private val running = AtomicReference<FilyModel?>()
    private var configuration: Configuration? = null

    /** True when [path] is the loaded model. */
    fun isLoaded(path: String): Boolean = model != null && configuration?.path == path

    /** Loads [path] and reads [prefix], the start that every prompt shares. */
    suspend fun load(path: String, prefix: String) {
        val request = Configuration(path, prefix)
        if (configuration == request && model != null) return
        closeCurrent()
        var opened: FilyModel? = null
        try {
            model = withContext(lane) { openModel(request).also { opened = it } }
            configuration = request
        } catch (error: Throwable) {
            opened?.let { orphan -> CoroutineScope(Dispatchers.IO).launch { runCatching { orphan.close() } } }
            throw error
        }
    }

    /** Like [complete], with room for a thought before the answer. Null when the prompt leaves too little room. */
    suspend fun think(prompt: String, grammar: String): FilyGeneration? = try {
        complete(prompt, grammar, MAX_THINKING_TOKENS)
    } catch (_: ReadException.LimitExceeded) {
        null
    }

    /**
     * Reads the start of the next prompt ahead of time, so the first question waits less. The engine keeps what
     * it read; the one token it then writes is thrown away.
     */
    suspend fun readAhead(head: String) {
        complete(head + "<|im_start|>", "", 1)
    }

    suspend fun complete(prompt: String, grammar: String): FilyGeneration = complete(prompt, grammar, MAX_TOKENS)

    private suspend fun complete(prompt: String, grammar: String, maxTokens: Int): FilyGeneration {
        val active = checkNotNull(model) { "Fily model is not loaded" }
        val queuedAt = SystemClock.elapsedRealtime()
        return withContext(lane) { generate(active, prompt, grammar, maxTokens, queuedAt) }
    }

    /** Stops the request in flight. Idle calls are ignored so they cannot cancel the next request. */
    fun cancel() {
        running.get()?.let { current -> runCatching { current.cancel() } }
    }

    override fun close() {
        val active = model
        model = null
        configuration = null
        if (active != null) {
            runCatching { active.cancel() }
            CoroutineScope(Dispatchers.IO).launch { runCatching { active.close() } }
        }
    }

    private fun openModel(request: Configuration): FilyModel {
        val tracing = Trace.isEnabled()
        if (tracing) Trace.beginSection("XfilesFilyLoad")
        try {
            return FilyModel(request.path, request.prefix)
        } finally {
            if (tracing) Trace.endSection()
        }
    }

    private suspend fun closeCurrent() {
        val previous = model ?: return
        model = null
        configuration = null
        withContext(lane) { runCatching { previous.close() } }
    }

    private fun generate(engine: FilyModel, prompt: String, grammar: String, maxTokens: Int, queuedAt: Long): FilyGeneration {
        running.set(engine)
        val tracing = Trace.isEnabled()
        if (tracing) {
            Trace.setCounter("XfilesFilyQueueMs", SystemClock.elapsedRealtime() - queuedAt)
            Trace.beginSection("XfilesFilyGenerate")
        }
        try {
            val output = engine.complete(prompt, grammar, maxTokens.toUInt())
            if (tracing) {
                Trace.setCounter("XfilesFilyFirstTokenMs", output.firstTokenMs.toLong())
                Trace.setCounter("XfilesFilyPrefillTokens", output.prefillTokens.toLong())
                Trace.setCounter("XfilesFilyReusedTokens", output.reusedTokens.toLong())
            }
            Log.i(TAG, "prefill ${output.prefillTokens} tokens (${output.prefillMs} ms), reused ${output.reusedTokens}, " +
                "first token ${output.firstTokenMs} ms, total ${output.elapsedMs} ms, ${output.tokens} generated")
            return FilyGeneration(
                text = output.text,
                tokens = output.tokens.toInt(),
                firstTokenMs = output.firstTokenMs.toLong(),
                elapsedMs = output.elapsedMs.toLong(),
                prefillTokens = output.prefillTokens.toInt(),
                reusedTokens = output.reusedTokens.toInt(),
                prefillMs = output.prefillMs.toLong(),
            )
        } catch (error: ReadException.Cancelled) {
            throw CancellationException("Fily request cancelled").apply { initCause(error) }
        } finally {
            if (tracing) Trace.endSection()
            running.compareAndSet(engine, null)
        }
    }

    private data class Configuration(val path: String, val prefix: String)

    private companion object {
        const val TAG = "FilyInference"
        const val MAX_TOKENS = 128
        /** The engine's own limit: about 75 tokens of thought in practice, then an answer. */
        const val MAX_THINKING_TOKENS = 256
    }
}
