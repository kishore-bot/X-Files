package com.xfiles.feature.reader

import com.xfiles.design.EzAlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.xfiles.core.documents.FilePreview
import com.xfiles.core.documents.PdfPageText
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private sealed interface TranslationState {
    data class Status(val message: String) : TranslationState
    data class Result(val text: String) : TranslationState
    data object Failed : TranslationState
}

// Keep one model pair open per request. Cancellation closes it even during a language download.
private fun translate(text: String, source: String, target: String) = flow<TranslationState> {
    val options = TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()
    val client = Translation.getClient(options)
    try {
        emit(TranslationState.Status("Preparing languages…"))
        client.downloadModelIfNeeded().await()
        emit(TranslationState.Status("Translating on this device…"))
        emit(TranslationState.Result(client.translate(text).await()))
    } finally {
        client.close()
    }
}.flowOn(Dispatchers.Default).catch { emit(TranslationState.Failed) }

// Bound each request and prefer paragraph or word boundaries. Never split a UTF-16 pair.
private fun sections(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(text.length, start + 3000)
        if (end < text.length) {
            val range = end - 1 downTo start + 1500
            val cut = range.firstOrNull { text[it] == '\n' } ?: range.firstOrNull { text[it].isWhitespace() }
            if (cut != null) end = cut + 1
            if (text[end - 1].isHighSurrogate()) end--
        }
        text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        start = end
    }
}

@Composable
internal fun TranslationDialog(
    preview: FilePreview,
    visiblePage: Int?,
    pdfText: suspend (Int) -> PdfPageText?,
    dismiss: () -> Unit,
) {
    val page = remember { (preview as? FilePreview.Pdf)?.let { visiblePage ?: it.page } }
    val languages = remember {
        TranslateLanguage.getAllLanguages().associateWith { Locale.forLanguageTag(it).displayLanguage }
            .toList().sortedBy { it.second }
    }
    var source by remember { mutableStateOf("en") }
    var target by remember {
        mutableStateOf(Locale.getDefault().language.takeIf { code -> code != "en" && languages.any { it.first == code } } ?: "es")
    }
    var parts by remember { mutableStateOf<List<String>?>(null) }
    var index by remember { mutableIntStateOf(0) }
    var request by remember { mutableIntStateOf(0) }
    var truncated by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val text = when (preview) {
                is FilePreview.Pdf -> pdfText(page ?: preview.page)?.text.orEmpty()
                is FilePreview.Structured -> {
                    val content = withContext(Dispatchers.Default) { preview.document.plainText(1_000_000) }
                    truncated = preview.document.truncated || content.length == 1_000_000
                    content
                }
                is FilePreview.Text -> preview.content.also { truncated = preview.truncated }
                is FilePreview.Html -> preview.text.content.also { truncated = preview.text.truncated }
                else -> ""
            }
            parts = withContext(Dispatchers.Default) { sections(text) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            parts = emptyList()
        }
    }
    val chunks = parts
    EzAlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (page == null) "Translate document" else "Translate page ${page + 1}") },
        text = {
            when {
                chunks == null -> Text("Reading text…")
                chunks.isEmpty() -> Text("No readable text found in this preview.")
                else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LanguageMenu("From", source, languages) { source = it; request = 0 }
                    LanguageMenu("To", target, languages) { target = it; request = 0 }
                    if (truncated) Text("Only the available preview text is included.")
                    if (chunks.size > 1) {
                        Text("Section ${index + 1} of ${chunks.size}")
                        Row {
                            TextButton(onClick = { index-- }, enabled = index > 0) { Text("Previous") }
                            TextButton(onClick = { index++ }, enabled = index < chunks.lastIndex) { Text("Next") }
                        }
                    }
                    if (request == 0) {
                        Text(chunks[index].take(180), maxLines = 4)
                        Text("Translation runs on this device. Missing languages will download when you tap Translate.")
                    } else key(index, request) {
                        val state by remember { translate(chunks[index], source, target) }
                            .collectAsState(initial = TranslationState.Status("Preparing…"))
                        when (val current = state) {
                            is TranslationState.Status -> Text(current.message)
                            is TranslationState.Result -> {
                                Surface(color = androidx.compose.ui.graphics.Color.White, shape = MaterialTheme.shapes.small) {
                                    androidx.compose.foundation.Image(
                                        androidx.compose.ui.res.painterResource(R.drawable.google_translate_attribution),
                                        contentDescription = "Powered by Google Translate",
                                        modifier = Modifier.padding(8.dp),
                                    )
                                }
                                SelectionContainer { Text(current.text) }
                            }
                            TranslationState.Failed -> Text("Translation failed. Check your connection for language downloads and try again.")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { request++ }, enabled = !chunks.isNullOrEmpty() && source != target) {
                Text("Translate with Google")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
private fun LanguageMenu(label: String, code: String, options: List<Pair<String, String>>, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label  ·  ${Locale.forLanguageTag(code).displayLanguage}")
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 300.dp)) {
            options.forEach { (id, language) ->
                DropdownMenuItem(text = { Text(language) }, onClick = { select(id); expanded = false })
            }
        }
    }
}
