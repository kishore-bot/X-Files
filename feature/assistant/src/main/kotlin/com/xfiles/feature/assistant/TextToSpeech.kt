package com.xfiles.feature.assistant

import android.content.Context
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.UUID
import android.speech.tts.TextToSpeech as AndroidTts

/**
 * Fily's voice. It asks for Google's speech package ("Speech Recognition & Synthesis from Google", [GOOGLE_SPEECH]),
 * the one Fily sends users to for speech, instead of whatever engine the phone defaults to (often a maker's own,
 * with different voices). When that package is missing or disabled, Android falls back to the phone's default.
 */
class TextToSpeech(context: Context) {
    private val _state = MutableStateFlow(TtsState.Idle)
    val state: StateFlow<TtsState> = _state

    private var tts: AndroidTts? = null
    private var ready = false
    /** A reply that arrived before the engine finished starting; spoken once it is ready. */
    private var pending: Pair<String, String?>? = null

    init {
        tts = AndroidTts(context, { status ->
            ready = status == AndroidTts.SUCCESS
            val waiting = pending
            pending = null
            if (!ready) {
                Log.w(TAG, "Speech engine failed to start ($status)")
                _state.value = TtsState.Error
            } else if (waiting != null) {
                speak(waiting.first, waiting.second)
            }
        }, GOOGLE_SPEECH)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { _state.value = TtsState.Speaking }
            override fun onDone(utteranceId: String?) { _state.value = TtsState.Idle }
            // Android still requires this abstract callback. Route both API variants through one handler.
            @Deprecated("Use onError(utteranceId, errorCode)")
            override fun onError(utteranceId: String?) = onError(utteranceId, AndroidTts.ERROR)

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(TAG, "Speech playback failed ($errorCode)")
                _state.value = TtsState.Error
            }
        })
    }

    /**
     * Speaks [text] in [language] (BCP-47) with an installed offline voice for it; otherwise the engine's current
     * voice, so the reply is never silent just because a matching voice is missing.
     */
    fun speak(text: String, language: String? = null) {
        val engine = tts ?: return
        if (!ready) {
            pending = text to language
            return
        }
        val preferred = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        val voices = engine.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired && "notInstalled" !in it.features.orEmpty()
        }
        val voice = voices.firstOrNull { it.locale == preferred }
            ?: voices.firstOrNull { it.locale.language == preferred.language }
            ?: voices.firstOrNull { it.locale == Locale.getDefault() }
        if (voice != null) engine.setVoice(voice)
        if (engine.speak(text, AndroidTts.QUEUE_FLUSH, null, UUID.randomUUID().toString()) != AndroidTts.SUCCESS) {
            _state.value = TtsState.Error
        }
    }

    fun stop() {
        pending = null
        tts?.stop()
        _state.value = TtsState.Idle
    }

    fun destroy() {
        pending = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private companion object {
        const val TAG = "EzSpeech"
    }
}

/** "Speech Recognition & Synthesis from Google": the speech recognizer, its language packs and the voices. */
internal const val GOOGLE_SPEECH = "com.google.android.tts"

@Composable
fun rememberTextToSpeech(): TextToSpeech {
    val context = LocalContext.current
    val tts = remember(context) { TextToSpeech(context) }
    DisposableEffect(tts) { onDispose { tts.destroy() } }
    return tts
}
