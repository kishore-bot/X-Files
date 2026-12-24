package com.xfiles.feature.assistant

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import android.app.Application
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xfiles.documentengine.FilyGeneration
import com.xfiles.documentengine.FilyInference
import com.xfiles.feedback.FeedbackResult
import com.xfiles.feedback.FeedbackSender
import com.xfiles.feedback.ReplyProblem
import com.xfiles.feedback.ReplyWords
import com.xfiles.feedback.replyReport
import com.xfiles.fily.AssistantAccess
import com.xfiles.fily.AssistantModel
import com.xfiles.fily.FilyDocuments
import com.xfiles.fily.FilyNavigator
import com.xfiles.fily.FilyPrefKeys
import com.xfiles.fily.FilyMemory
import com.xfiles.fily.FilyPersonal
import com.xfiles.fily.FilyPreferences
import com.xfiles.fily.FilyReminders
import com.xfiles.fily.FilyPrompt
import com.xfiles.fily.FilySession
import com.xfiles.fily.FilyTidy
import com.xfiles.fily.ModelInstall
import com.xfiles.fily.ReaderControl
import com.xfiles.fily.SpeechLanguageSupport
import com.xfiles.fily.ToolExecutor
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
class FilyViewModel @Inject internal constructor(
    application: Application,
    private val downloads: AndroidModelDownloads,
    private val inference: FilyInference,
    /** The process-wide policy, shared with the About switches and the Android AppFunctions. */
    val access: AssistantAccess,
    private val preferences: FilyPreferences,
    private val feedback: FeedbackSender,
    private val reminders: FilyReminders,
    private val memory: FilyMemory,
) : AndroidViewModel(application) {
    val install = downloads.state(AssistantModel.Fily)
    private val mutableUi = MutableStateFlow(FilyUiState())
    val ui = mutableUi.asStateFlow()
    private val mutableGeneration = MutableStateFlow<FilyGeneration?>(null)
    val generation = mutableGeneration.asStateFlow()
    private var request: Job? = null
    /** One model load at a time: the warm-up when the panel opens and a question that needs the model share it. */
    private val loading = Mutex()

    private val mutableSpeechLanguage = MutableStateFlow(preferences.get(FilyPrefKeys.SPEECH_LANGUAGE)?.takeIf(String::isNotBlank))
    /** The picked recognition and speech language (BCP-47), or null for the phone's own English. */
    val speechLanguage: StateFlow<String?> = mutableSpeechLanguage.asStateFlow()
    private val mutableSpeechLanguages = MutableStateFlow(SpeechLanguageSupport())
    val speechLanguages: StateFlow<SpeechLanguageSupport> = mutableSpeechLanguages.asStateFlow()
    private val mutableThinking = MutableStateFlow(preferences.get(FilyPrefKeys.THINKING) != "off")
    /** Whether Fily thinks before answering harder document questions; only offered when [canThink]. */
    val thinking: StateFlow<Boolean> = mutableThinking.asStateFlow()
    val canThink: Boolean get() = AssistantModel.Fily.thinks

    /** Kept alive while the system downloads a language pack the user asked for. */
    private var languageDownloader: SpeechRecognizer? = null

    fun createSession(
        documents: FilyDocuments,
        reader: ReaderControl,
        fileNames: () -> List<String>,
        navigator: FilyNavigator,
        tidy: FilyTidy? = null,
    ): FilySession {
        val tools = ToolExecutor(access, documents, reader, navigator, tidy)
        return FilySession(
            // Only questions that need the model reach here; screen commands are answered before it loads.
            complete = { prompt, grammar ->
                ensureModel()
                val result = inference.complete(prompt, grammar)
                mutableGeneration.value = result
                result.text
            },
            tools = tools,
            access = access,
            today = { LocalDate.now().toString() },
            reader = reader,
            fileNames = fileNames,
            progress = { step -> mutableUi.value.takeIf { it.working }?.let { mutableUi.value = it.copy(progress = step) } },
            personal = FilyPersonal(memory, reminders),
            think = { if (canThink && mutableThinking.value) ::thinkThrough else null },
        )
    }

    private suspend fun thinkThrough(prompt: String, grammar: String): String? {
        ensureModel()
        val result = inference.think(prompt, grammar) ?: return null
        mutableGeneration.value = result
        return result.text
    }

    /** Takes effect at the next question. */
    fun setThinking(on: Boolean) {
        preferences.put(FilyPrefKeys.THINKING, if (on) "on" else "off")
        mutableThinking.value = on
    }

    fun setEnabled(enabled: Boolean) {
        access.setEnabled(enabled)
        if (!enabled) stop()
    }

    fun setContentAccess(allowed: Boolean) {
        access.setContentAccess(allowed)
        if (!allowed) stop()
    }

    fun download() = downloads.download(AssistantModel.Fily)
    fun import(uri: String) = downloads.import(AssistantModel.Fily, listOf(uri))
    fun cancelDownload() = downloads.cancel(AssistantModel.Fily)

    /** Removes the Fily model from the phone; Fily stops first, so nothing is answering from the files. */
    fun deleteModel() {
        stop()
        downloads.delete(AssistantModel.Fily)
    }

    /** Lists the recognizer's languages (installed and downloadable). Off the main thread except the system call. */
    fun refreshSpeechLanguages() {
        viewModelScope.launch {
            mutableSpeechLanguages.value = try {
                querySpeechLanguages(getApplication())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                Log.w("XfilesFily", "Speech languages unavailable", error)
                SpeechLanguageSupport()
            }
        }
    }

    /** Remembers the pick; null goes back to the phone's English. Takes effect at the next listen. */
    fun selectSpeechLanguage(tag: String?) {
        preferences.put(FilyPrefKeys.SPEECH_LANGUAGE, tag.orEmpty())
        mutableSpeechLanguage.value = tag
    }

    /** Asks the system for an offline pack; the list is refreshed when the user reopens the picker. */
    fun downloadSpeechLanguage(tag: String) {
        viewModelScope.launch {
            languageDownloader?.destroy()
            languageDownloader = triggerSpeechLanguageDownload(getApplication(), tag)
        }
    }

    fun ask(session: FilySession, alternatives: List<String>) {
        if (request?.isActive == true) return
        val words = session.bestTranscript(alternatives).takeIf { it.isNotBlank() } ?: return
        if (!access.enabled.value) {
            mutableUi.value = FilyUiState(request = words, error = "Fily is switched off. Turn it on in Fily settings.")
            return
        }
        mutableUi.value = FilyUiState(request = words, working = true)
        request = viewModelScope.launch {
            try {
                access.requireEnabled()
                // Screen commands ("previous page", "scroll up") answer at once; the model loads only for a question.
                val reply = session.ask(words)
                if (access.enabled.value) mutableUi.value = FilyUiState(request = words, reply = reply)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (missing: ModelMissing) {
                mutableUi.value = FilyUiState(request = words, error = "Download Fily's model in Fily settings to ask questions.")
            } catch (error: Exception) {
                Log.w("XfilesFily", "On-device inference failed", error)
                mutableUi.value = FilyUiState(request = words, error = "Fily could not answer. Try again.")
            } catch (error: LinkageError) {
                Log.e("XfilesFily", "Native inference unavailable", error)
                mutableUi.value = FilyUiState(request = words, error = "Fily’s local model is unavailable on this device.")
            }
        }
    }

    /** False in builds without the reporting service. */
    val canReportReplies: Boolean get() = feedback.available

    /** Reports the reply on screen. [includeWords] adds the request and the reply, which can quote a document. */
    fun reportReply(problem: ReplyProblem, includeWords: Boolean) {
        val current = mutableUi.value
        val reply = current.reply ?: return
        if (current.reportSending) return
        val words = if (includeWords) ReplyWords(current.request.orEmpty(), reply) else null
        val sending = current.copy(reportSending = true, reportResult = null)
        mutableUi.value = sending
        viewModelScope.launch {
            val result = feedback.send(replyReport(problem, AssistantModel.Fily.files.single().name, words))
            // Skipped when Fily was closed meanwhile: the report still goes out, with nothing left to show it on.
            mutableUi.compareAndSet(sending, sending.copy(reportSending = false, reportResult = result))
        }
    }

    fun stop() {
        request?.cancel()
        inference.cancel()
        inference.close()
        mutableUi.value = FilyUiState()
    }

    /**
     * Loads the model in the background when the Fily panel opens, so the first question doesn't wait for it.
     * Screen commands never wait for this; a failure here is retried by the question that needs the model.
     * With a file open, it also reads the start of the prompt while the user is still speaking.
     */
    fun warmUp(session: FilySession? = null) {
        if (!access.enabled.value || install.value != ModelInstall.Installed) return
        viewModelScope.launch {
            try {
                ensureModel()
                if (request?.isActive != true) session?.promptHead()?.let { inference.readAhead(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("XfilesFily", "Fily warm-up failed", error)
            } catch (error: LinkageError) {
                Log.e("XfilesFily", "Native inference unavailable", error)
            }
        }
    }

    /**
     * Loads the model on the CPU unless it is already loaded. The GPU is not used: on phones its load and
     * first answer took far longer than the CPU, and a slow or wrong GPU answer stalled every request.
     */
    private suspend fun ensureModel(): Unit = loading.withLock {
        if (install.value != ModelInstall.Installed) throw ModelMissing()
        val folder = downloads.folder(AssistantModel.Fily) ?: throw ModelMissing()
        val path = File(folder, AssistantModel.Fily.files.single().name).absolutePath
        if (!inference.isLoaded(path)) {
            withContext(Dispatchers.IO) { inference.load(path, preferGpu = false, FilyPrompt.STABLE_PREFIX) }
        }
    }

    private class ModelMissing : IllegalStateException("The Fily model is not installed")

    override fun onCleared() {
        stop()
        languageDownloader?.destroy()
        languageDownloader = null
        super.onCleared()
    }
}

data class FilyUiState(
    val request: String? = null,
    val reply: String? = null,
    val working: Boolean = false,
    /** What Fily is doing while [working] ("Reading Falcon meeting notes…"); null before the first step. */
    val progress: String? = null,
    val error: String? = null,
    /** The report about [reply]: being sent, then how it went. */
    val reportSending: Boolean = false,
    val reportResult: FeedbackResult? = null,
)
