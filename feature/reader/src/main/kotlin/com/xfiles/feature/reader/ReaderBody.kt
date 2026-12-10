package com.xfiles.feature.reader

import androidx.compose.runtime.getValue
import android.graphics.Bitmap
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xfiles.design.LocalEzDarkTheme
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.FilePreview
import com.xfiles.core.documents.PdfRasterRegion
import com.xfiles.core.documents.PdfPageText
import com.xfiles.documents.PdfMarkup
import com.xfiles.documents.structure.DocumentFormat
import kotlinx.coroutines.CancellationException

/**
 * The document area under the bars: the page grid, a loading or error message, or the viewer for the
 * open file's preview. Stateless: panels come from [ui] and changes go out through [onEvent]. The page
 * style is provided to every viewer here, with the text colour that contrasts with its page.
 */
@Composable
internal fun ReaderBody(
    modifier: Modifier,
    state: ReaderState,
    ui: ReaderUiState,
    onEvent: (ReaderUiEvent) -> Unit,
    pageStyle: PageStyle,
    gallery: GalleryUiState,
    paged: GallerySession?,
    rotation: Int,
    rotationOf: (String) -> Int,
    markup: PdfMarkupState,
    pdfFind: PdfFindState,
    structuredEdits: StructuredEditSession?,
    onBack: () -> Unit,
    /** Closes the reader; an EPUB book has no top bar of its own, so its own close control calls this. */
    onClose: () -> Unit,
    /** Opens Fily; an EPUB book's own bar carries the mic, since the reader's bar is hidden for it. */
    onFily: () -> Unit,
    onPassword: (String) -> Unit,
    onPage: (Int) -> Unit,
    onPdfPageSettled: (Int) -> Unit,
    onPdfQuery: (String) -> Unit,
    onAddMarkup: (PdfMarkup) -> Unit,
    pdfThumbnail: suspend (Int) -> Bitmap?,
    pdfText: suspend (Int) -> PdfPageText?,
    /** One page of the open PDF, for the continuous view; see DocumentAnalysisViewModel.pagePreview. */
    pagePreview: suspend (Int) -> FilePreview.Pdf?,
    pdfRegion: suspend (Int, PdfRasterRegion) -> Bitmap?,
    onOpenArchiveEntry: (Uri) -> Unit,
    onGalleryPage: (Int) -> Unit,
    galleryPage: suspend (Int, Int) -> Bitmap?,
    galleryAnimation: suspend (Int, Int) -> AnimatedImageDrawable?,
    pictureAnimation: suspend (FileEntry, Int) -> AnimatedImageDrawable?,
) {
    val ready = state as? ReaderState.Ready
    val gridPdf = ready?.preview as? FilePreview.Pdf
    val darkApp = LocalEzDarkTheme.current
    val text = ready?.preview as? FilePreview.Text
    val name = ready?.file?.name.orEmpty()
    val article = text != null && (text.markdown != null ||
        (!isSourceCode(name) && !name.endsWith(".json", ignoreCase = true)))
    val colors = if (article) pageStyle.articleColors(darkApp) else pageStyle.readerColors(darkApp)
    Box(modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        if (ui.showGrid && gridPdf != null) {
            PdfPageGrid(
                pageCount = gridPdf.pageCount,
                current = ui.visiblePdfPage ?: gridPdf.page,
                load = pdfThumbnail,
                paperColor = colors.page,
                colorFilter = pageStyle.pdfFilter(darkApp),
                onOpen = { index ->
                    onEvent(ReaderUiEvent.SetGrid(false))
                    onPage(index)
                },
                onClose = { onEvent(ReaderUiEvent.SetGrid(false)) },
            )
        } else when (state) {
            ReaderState.Loading -> CircularProgressIndicator()
            ReaderState.ReadError -> Text("This file could not be opened. Try selecting it again.")
            ReaderState.EngineUnavailable -> Text("The document engine is unavailable on this device.")
            is ReaderState.Password -> {
                Text(state.file.name)
                DocumentPasswordDialog(state, onPassword, onBack)
            }
            is ReaderState.Failure -> Text(state.message)
            // A gallery keeps one key across page turns, so the pager is not recreated when the file changes.
            is ReaderState.Ready -> CompositionLocalProvider(
                LocalPageStyle provides pageStyle,
                LocalReaderColors provides colors,
                LocalTextSelectionColors provides colors.selectionColors(),
                LocalContentColor provides colors.text,
            ) {
                key(paged?.id ?: state.file.uri) {
                    ReaderPreview(
                        state = state,
                        ui = ui,
                        onEvent = onEvent,
                        gallery = gallery,
                        paged = paged,
                        rotation = rotation,
                        rotationOf = rotationOf,
                        markup = markup,
                        pdfFind = pdfFind,
                        structuredEdits = structuredEdits,
                        onPdfPageSettled = onPdfPageSettled,
                        onPdfQuery = onPdfQuery,
                        onAddMarkup = onAddMarkup,
                        pdfText = pdfText,
                        pagePreview = pagePreview,
                        pdfRegion = pdfRegion,
                        onBack = onBack,
                        onClose = onClose,
                        onFily = onFily,
                        onOpenArchiveEntry = onOpenArchiveEntry,
                        onGalleryPage = onGalleryPage,
                        galleryPage = galleryPage,
                        galleryAnimation = galleryAnimation,
                        pictureAnimation = pictureAnimation,
                    )
                }
            }
        }
    }
}

/** The viewer for a ready file's preview; the kind of preview decides the view. */
@Composable
private fun ReaderPreview(
    state: ReaderState.Ready,
    ui: ReaderUiState,
    onEvent: (ReaderUiEvent) -> Unit,
    gallery: GalleryUiState,
    paged: GallerySession?,
    rotation: Int,
    rotationOf: (String) -> Int,
    markup: PdfMarkupState,
    pdfFind: PdfFindState,
    structuredEdits: StructuredEditSession?,
    onPdfPageSettled: (Int) -> Unit,
    onPdfQuery: (String) -> Unit,
    onAddMarkup: (PdfMarkup) -> Unit,
    pdfText: suspend (Int) -> PdfPageText?,
    pagePreview: suspend (Int) -> FilePreview.Pdf?,
    pdfRegion: suspend (Int, PdfRasterRegion) -> Bitmap?,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onFily: () -> Unit,
    onOpenArchiveEntry: (Uri) -> Unit,
    onGalleryPage: (Int) -> Unit,
    galleryPage: suspend (Int, Int) -> Bitmap?,
    galleryAnimation: suspend (Int, Int) -> AnimatedImageDrawable?,
    pictureAnimation: suspend (FileEntry, Int) -> AnimatedImageDrawable?,
) {
    when (val preview = state.preview) {
        is FilePreview.Text -> {
            val plain = ui.showSearch || ui.showSource
            val svg = isSvgName(state.file.name)
            val code = if (svg) ui.showSource else !ui.showSource && isSourceCode(state.file.name)
            val openSearch = { onEvent(ReaderUiEvent.SetSearch(true)) }
            val closeSearch = { onEvent(ReaderUiEvent.SetSearch(false)) }
            val json = remember(preview) {
                if (state.file.name.endsWith(".json", ignoreCase = true)) parseJsonOrNull(preview.content) else null
            }
            when {
                preview.markdown != null -> MarkdownPreview(
                    preview = preview,
                    fileName = state.file.name,
                    uri = state.file.uri,
                    searching = ui.showSearch,
                    onSearchOpen = openSearch,
                    onSearchClose = closeSearch,
                    onOpenSibling = onOpenArchiveEntry,
                )
                // SVG: the drawn picture by default, its highlighted markup under "Source".
                svg && !plain -> HtmlPreview(svgAsHtml(preview.content))
                !plain && json != null -> JsonTreePreview(json, preview.content)
                code -> CodePreview(
                    text = preview.content,
                    fileName = state.file.name,
                    truncated = preview.truncated,
                    searching = ui.showSearch,
                    onSearchOpen = openSearch,
                    onSearchClose = closeSearch,
                )
                else -> TextPreview(preview, ui.showSearch, onSearchClose = closeSearch)
            }
        }
        is FilePreview.Html ->
            if (ui.showSearch || ui.showSource) TextPreview(preview.text, ui.showSearch, onSearchClose = { onEvent(ReaderUiEvent.SetSearch(false)) })
            // Relative links open the sibling file through the same nested-open path as archive entries.
            else HtmlPreview(preview.html, baseUri = state.file.uri, onOpenSibling = onOpenArchiveEntry)
        FilePreview.Archive -> ArchiveBrowser(archive = state.file.uri, onOpenFile = onOpenArchiveEntry)
        is FilePreview.Structured -> {
            if (ui.showSearch || (ui.showSource && preview.source != null)) {
                val text = preview.source ?: remember(preview.document) {
                    val content = preview.document.plainText(256_000)
                    FilePreview.Text(content, preview.document.truncated || content.length >= 256_000)
                }
                TextPreview(text, ui.showSearch, onSearchClose = { onEvent(ReaderUiEvent.SetSearch(false)) })
            } else if (preview.document.info.format == DocumentFormat.Epub) {
                // An EPUB book brings its own chrome (with a close control and Fily), so the reader's bar is hidden for it.
                CompositionLocalProvider(LocalDocumentImages provides preview.document.images) {
                    BookPreview(preview.document, onClose = onClose, onFily = onFily)
                }
            } else {
                CompositionLocalProvider(LocalDocumentImages provides preview.document.images) {
                    StructuredPreview(preview.document, structuredEdits)
                }
            }
        }
        is FilePreview.Picture -> if (paged != null && gallery is GalleryUiState.Paged) {
            GalleryPager(
                session = paged,
                seed = gallery.seed,
                seedUri = gallery.seedUri,
                rotationOf = rotationOf,
                onSettle = onGalleryPage,
                load = galleryPage,
                animate = galleryAnimation,
            )
        } else {
            // GIF, WebP and AVIF play here too; stills get null and stay on the bitmap.
            val animation by produceState<AnimatedImageDrawable?>(null, state.file.uri, preview.bitmap) {
                value = try {
                    pictureAnimation(state.file, maxOf(preview.bitmap.width, preview.bitmap.height))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            ReaderImage(
                bitmap = preview.bitmap,
                description = state.file.name,
                rotation = rotation,
                regions = rememberPictureRegions(state.file.uri),
                animated = animation,
                animating = true,
                pictureKey = state.file.uri.toString(),
            )
        }
        is FilePreview.Pdf -> ReaderPdfPage(
            ready = state,
            preview = preview,
            ui = ui,
            onEvent = onEvent,
            markup = markup,
            pdfFind = pdfFind,
            pdfText = pdfText,
            loadPage = pagePreview,
            loadRegion = pdfRegion,
            onAddMarkup = onAddMarkup,
            onPdfPageSettled = onPdfPageSettled,
            onPdfQuery = onPdfQuery,
        )
        is FilePreview.Media -> MediaScreen(state.file, preview.video, onBack)
        FilePreview.Unsupported -> ExternalOpen(state.file)
    }
}

@Composable
private fun MarkdownPreview(
    preview: FilePreview.Text,
    fileName: String,
    uri: Uri,
    searching: Boolean,
    onSearchOpen: () -> Unit,
    onSearchClose: () -> Unit,
    onOpenSibling: (Uri) -> Unit,
) {
    var source by rememberSaveable { mutableStateOf(false) }
    val html = preview.markdown?.html
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (LocalViewerChrome.current.visible || source || html == null) {
            Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !source, onClick = { source = false }, label = { Text("Preview") })
                FilterChip(selected = source, onClick = { source = true }, label = { Text("Source") })
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                source -> CodePreview(
                    text = preview.content,
                    fileName = fileName,
                    truncated = preview.truncated,
                    language = "markdown",
                    searching = searching,
                    onSearchOpen = onSearchOpen,
                    onSearchClose = onSearchClose,
                )
                html != null -> HtmlPreview(
                    html, baseUri = uri, onOpenSibling = onOpenSibling, markdown = true,
                    truncated = preview.truncated, searching = searching, onSearchClose = onSearchClose,
                )
                else -> Text(
                    "The Markdown preview is unavailable. Open Source to read the file.",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
        }
    }
}
