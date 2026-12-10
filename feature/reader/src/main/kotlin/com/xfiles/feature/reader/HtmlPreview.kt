package com.xfiles.feature.reader

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.xfiles.design.rememberHaptics
import com.xfiles.feature.reader.domain.HtmlLinkAction
import com.xfiles.feature.reader.domain.classifyHtmlLink
import java.io.ByteArrayInputStream

/**
 * A local web page, shown read-only. Scripts, network loads, and file or content access stay off, so
 * opening a page can't track the reader or leak the file. Links: `#anchors` scroll in place, files next to
 * the page open in the reader, and web or mail links open in another app after a confirmation.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
internal fun HtmlPreview(
    html: String,
    baseUri: Uri? = null,
    onOpenSibling: (Uri) -> Unit = {},
    markdown: Boolean = false,
    truncated: Boolean = false,
    searching: Boolean = false,
    onSearchClose: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val style = LocalPageStyle.current
    // Web documents retain authored styling in Original and Standard. Fixed reading styles tint the page.
    val palette = LocalReaderColors.current.takeIf { markdown || style == PageStyle.Dark || style == PageStyle.Sepia }
    val textZoom = if (markdown) (LocalDensity.current.fontScale * LocalTextScale.current * 100).toInt() else null
    // The page keeps an about:blank base, so relative hrefs reach the link handler as written.
    val pageUrl = "about:blank"
    var pendingLink by rememberSaveable(html) { mutableStateOf<String?>(null) }
    val siblingHandler by rememberUpdatedState(onOpenSibling)
    val chromeTap by rememberUpdatedState(LocalViewerChrome.current.toggle)
    val progress = LocalViewerProgress.current
    var readingOffset by remember(progress) { mutableIntStateOf(progress?.number("html-y")?.coerceAtLeast(0) ?: 0) }
    var readingX by remember(progress) { mutableIntStateOf(progress?.number("html-x")?.coerceAtLeast(0) ?: 0) }
    var restoring by remember { mutableStateOf(true) }
    var restoreGeneration by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    SaveViewerProgress("html-x") { readingX.toString().takeUnless { restoring } }
    SaveViewerProgress("html-y") { readingOffset.toString().takeUnless { restoring } }
    // The assistant pages this web view through the handle while it is on screen.
    val webHandle = remember { WebViewHandle() }
    val search = rememberTextFieldState()
    val query = if (searching) search.text.toString().trim().take(256) else ""
    var matched by remember { mutableIntStateOf(0) }
    var selected by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, restoring, searching) {
        matched = 0
        selected = 0
        val view = webHandle.view ?: return@LaunchedEffect
        if (query.isBlank() || restoring) view.clearMatches() else view.findAllAsync(query)
    }
    val registerScroll = LocalViewerScroll.current
    DisposableEffect(registerScroll) {
        val unregister = registerScroll(WebViewScroll(webHandle))
        onDispose { unregister() }
    }
    val background = palette?.page ?: Color.White
    val shape = RoundedCornerShape(if (markdown) 4.dp else 16.dp)
    // The reading colours go in as a stylesheet ahead of the page; the page itself is unchanged.
    val pageHtml = remember(html, palette, markdown, truncated) {
        when {
            markdown && palette != null -> markdownReadingHtml(html, palette, truncated)
            palette != null -> readingHtml(html, palette)
            else -> html
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (searching) {
            TextFindBar(
                search = search,
                result = when {
                    query.isBlank() -> null
                    matched == 0 -> "0 / 0"
                    else -> "${selected + 1} / $matched"
                },
                hasPrevious = matched > 1,
                hasNext = matched > 1,
                onPrevious = { webHandle.view?.findNext(false) },
                onNext = { webHandle.view?.findNext(true) },
                onClose = onSearchClose,
            )
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth().clip(shape).background(background),
            factory = { viewContext ->
                WebView(viewContext).apply {
                    setBackgroundColor(Color.White.toArgb())
                    settings.apply {
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        blockNetworkLoads = true
                        blockNetworkImage = true
                        domStorageEnabled = false
                        setGeolocationEnabled(false)
                        builtInZoomControls = true
                        displayZoomControls = false
                        loadWithOverviewMode = true
                        useWideViewPort = true
                    }
                    // A tap on the page itself hides or shows the bars; links keep their own tap, and double-tap still zooms.
                    val taps = GestureDetector(viewContext, object : GestureDetector.SimpleOnGestureListener() {
                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            val type = hitTestResult.type
                            if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                                chromeTap()
                            }
                            return false
                        }
                    })
                    setOnTouchListener { _, event ->
                        taps.onTouchEvent(event)
                        false
                    }
                    setOnScrollChangeListener { _, x, y, _, _ ->
                        if (!restoring) {
                            readingX = x
                            readingOffset = y
                        }
                    }
                    setFindListener { active, count, done ->
                        if (done) {
                            selected = active
                            matched = count
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String?) {
                            val generation = restoreGeneration
                            view.postVisualStateCallback(generation, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (requestId == restoreGeneration) {
                                        view.scrollTo(readingX, readingOffset)
                                        readingX = view.scrollX
                                        readingOffset = view.scrollY
                                        restoring = false
                                    }
                                }
                            })
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                            if (request.url.scheme == "data") null else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val url = request.url
                            return when (val action = classifyHtmlLink(viewContext, baseUri, url, pageUrl)) {
                                // Same-document fragments are left to the web view, which scrolls to the anchor.
                                HtmlLinkAction.ScrollInPlace -> false
                                is HtmlLinkAction.External -> {
                                    if (request.hasGesture()) pendingLink = action.url
                                    true
                                }
                                is HtmlLinkAction.Sibling -> {
                                    if (request.hasGesture()) siblingHandler(action.uri)
                                    true
                                }
                                HtmlLinkAction.Ignore -> true // The viewer itself never navigates.
                            }
                        }
                    }
                    webHandle.view = this
                }
            },
            update = { view ->
                view.setBackgroundColor(background.toArgb())
                if (textZoom != null && view.settings.textZoom != textZoom) view.settings.textZoom = textZoom
                if (view.tag != pageHtml.hashCode()) {
                    view.tag = pageHtml.hashCode()
                    restoring = true
                    restoreGeneration++
                    view.loadDataWithBaseURL(pageUrl, pageHtml, "text/html", "utf-8", null)
                }
            },
            onRelease = {
                if (webHandle.view === it) webHandle.view = null
                it.setFindListener(null)
                it.destroy()
            },
        )
        pendingLink?.let { link ->
            AlertDialog(
                onDismissRequest = { pendingLink = null },
                title = { Text("Open this link?") },
                text = { Text(link, maxLines = 4) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingLink = null
                        if (openExternalLink(context, link)) haptics.confirm() else haptics.reject()
                    }) { Text("Open") }
                },
                dismissButton = { TextButton(onClick = { pendingLink = null }) { Text("Cancel") } },
            )
        }
    }
}

/** Opens [link] in an app that handles it. False when no app can. */
private fun openExternalLink(context: Context, link: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
    true
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, "No app can open this link.", Toast.LENGTH_SHORT).show()
    false
}

/**
 * [html] with a reading-theme stylesheet at the start of its head (or before everything when it has none).
 * Backgrounds and text colours are forced with !important so the page's own colours yield; links keep the
 * palette's secondary tone. The page's markup and scripts (none run) are untouched.
 */
internal fun readingHtml(html: String, palette: ReaderColors): String {
    val page = palette.page.hex()
    val text = palette.text.hex()
    val link = palette.link.hex()
    val grid = palette.grid.hex()
    val css = "<style>html,body{background:$page !important;color:$text !important}" +
        "body *{color:inherit}" +
        "a{color:$link !important}" +
        "table,th,td,pre,code,blockquote{background:transparent !important}" +
        "th,td,pre,blockquote{border-color:$grid !important}</style>"
    val head = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
    return if (head != null) html.replaceRange(head.range, head.value + css) else css + html
}

private fun Color.hex(): String = "#%06X".format(toArgb() and 0xFFFFFF)

private fun markdownReadingHtml(html: String, palette: ReaderColors, truncated: Boolean): String {
    val theme = if (palette.dark) "dark" else "light"
    // Override the generated palette while keeping the renderer's syntax token colours.
    val border = palette.grid.hex()
    val surface = palette.header.hex()
    val css = "<style>:root[data-theme]{--bg:${palette.page.hex()};--fg:${palette.text.hex()};" +
        "--fg-muted:${palette.secondary.hex()};--border:$border;--border-light:${border}55;" +
        "--link:${palette.link.hex()};--blockquote-border:${palette.link.hex()};" +
        "--code-bg:$surface;--code-border:${border}77;" +
        "--table-header-bg:$surface;--table-stripe:${surface}66}</style>"
    val themed = html.replaceFirst("<html>", "<html data-theme=\"$theme\">").replaceFirst("</head>", "$css</head>")
    return if (truncated) themed.replaceFirst("</article>", "<p><em>Showing the beginning of this file.</em></p></article>") else themed
}
