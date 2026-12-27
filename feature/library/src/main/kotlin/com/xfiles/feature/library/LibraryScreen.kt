package com.xfiles.feature.library

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Animatable
import com.xfiles.design.rememberNavPill
import com.xfiles.design.settleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.key
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xfiles.core.documents.ArchiveHandoff
import com.xfiles.core.documents.FileBookmark
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.FileProgress
import com.xfiles.core.documents.FolderAccess
import com.xfiles.core.documents.FolderChild
import com.xfiles.core.documents.PlaybackProgress
import com.xfiles.core.documents.FolderLibrary
import com.xfiles.core.documents.LibraryContentSearch
import com.xfiles.core.documents.LibrarySearchHit
import com.xfiles.core.documents.LinkedFolder
import com.xfiles.core.documents.canPrint
import com.xfiles.design.BarIconButton
import com.xfiles.design.EzBadgeColors
import com.xfiles.design.EzChip
import com.xfiles.design.EzColors
import com.xfiles.design.EzControlSheet
import com.xfiles.design.EzDialog
import com.xfiles.design.EzEmptyCard
import com.xfiles.design.EzIcons
import com.xfiles.design.EzNavItem
import com.xfiles.design.EzNavigationBar
import com.xfiles.design.EzSectionPill
import com.xfiles.design.EzShapes
import com.xfiles.design.EzSpacing
import com.xfiles.design.EzTextButton
import com.xfiles.design.FileNameStyle
import com.xfiles.design.FileTypeTile
import com.xfiles.design.FilyMascot
import com.xfiles.design.GlassIconButton
import com.xfiles.design.LocalFilyOpen
import com.xfiles.design.LocalHapticsEnabled
import com.xfiles.design.EzMotion
import com.xfiles.design.LocalReducedMotion
import com.xfiles.design.PrimaryActionButton
import com.xfiles.design.rememberFrostedBackdrop
import com.xfiles.design.FrostedBackdrop
import com.xfiles.design.glass
import com.xfiles.design.glassCard
import com.xfiles.design.pressScale
import com.xfiles.design.rememberHaptics
import com.xfiles.documents.isArchiveName
import com.xfiles.documents.DocumentKind
import com.xfiles.documents.library.LibraryCategory
import com.xfiles.documents.library.libraryCategories
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/** Most files one share sends: the system share sheet takes a bounded list. */
internal const val MaxSharedFiles = 32

/** Side of a row's preview. */
internal val ThumbnailSize = 56.dp

/** Every filter chip, in display order; the list never changes, so it is built once. */
internal val Categories: List<LibraryCategory> = LibraryCategory.entries

/** Gutter every list item uses; the list itself has no horizontal padding, so rows align with the header. */
internal val RowGutter = Modifier.padding(horizontal = EzSpacing.Gutter)

/** Room the floating Open file button and the tab bar take at the end of the list. */
internal val PortraitClearance = 172.dp

@Composable
fun LibraryScreen(
    recentFiles: List<FileEntry>,
    listing: LibraryListing,
    category: LibraryCategory,
    lastViewed: Map<LibraryCategory, String>,
    playbackRevision: Long,
    playbackFor: (FileEntry) -> PlaybackProgress?,
    onCategory: (LibraryCategory) -> Unit,
    onQueryChange: (String) -> Unit,
    bookmarks: List<FileBookmark>,
    onBookmark: (FileBookmark) -> Unit,
    library: FolderLibrary,
    searchEnabled: Boolean,
    contentSearch: LibraryContentSearch,
    onSearchEnabled: (Boolean) -> Unit,
    onSearchInside: (String) -> Unit,
    onStopSearch: () -> Unit,
    onOpen: () -> Unit,
    onFile: (FileEntry) -> Unit,
    onShareFiles: (List<FileEntry>) -> Unit,
    onPrint: (FileEntry) -> Unit,
    onRemoveRecent: (FileEntry) -> Unit,
    onClear: () -> Unit,
    onAddFolder: () -> Unit,
    onRemoveFolder: (Uri) -> Unit,
    onReconnectFolder: (Uri) -> Unit = {},
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onTools: (LibraryTool) -> Unit,
    onFily: () -> Unit,
    onListedFiles: (List<FileEntry>) -> Unit,
    onSelectedFiles: (List<FileEntry>) -> Unit,
    /** A tab Fily asked for, by [HomeTab] name; [onTabRequestHandled] runs once it is shown. */
    tabRequest: String? = null,
    onTabRequestHandled: () -> Unit = {},
    folderBrowse: LibraryFolderBrowse? = null,
    onBrowseFolder: (LinkedFolder) -> Unit = {},
    onBrowseSubfolder: (FolderChild) -> Unit = {},
    onBrowseBack: () -> Unit = {},
    onBrowseClose: () -> Unit = {},
    onBrowseRefresh: () -> Unit = {},
    onSearchLibrary: () -> Unit = {},
) {
    val search = rememberTextFieldState()
    val query = search.text.toString().trim()
    val context = androidx.compose.ui.platform.LocalContext.current
    val tabPreferences = remember(context) { context.getSharedPreferences("library_view", 0) }
    var tab by rememberSaveable {
        mutableStateOf(HomeTab.entries.firstOrNull { it.name == tabPreferences.getString("tab", null) } ?: HomeTab.Library)
    }
    LaunchedEffect(tab) { tabPreferences.edit().putString("tab", tab.name).apply() }
    var showAsGrid by rememberSaveable { mutableStateOf(tabPreferences.getBoolean("grid", true)) }
    LaunchedEffect(showAsGrid) { tabPreferences.edit().putBoolean("grid", showAsGrid).apply() }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tabRequest) {
        val wanted = HomeTab.entries.firstOrNull { it.name == tabRequest } ?: return@LaunchedEffect
        toolsOpen = false
        tab = wanted
        onBrowseClose()
        onTabRequestHandled()
    }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var removingFolder by rememberSaveable { mutableStateOf<String?>(null) }
    // The multi-select set. It is cleared when the tab changes, and by the back gesture.
    val picked = remember { mutableStateListOf<FileEntry>() }
    val selection = picked.toList()
    SideEffect(selection) { onSelectedFiles(selection) }

    LaunchedEffect(onQueryChange) {
        snapshotFlow { search.text.toString().trim() }.collect(onQueryChange)
    }
    LaunchedEffect(tab) { picked.clear() }
    BackHandler(enabled = picked.isNotEmpty()) { picked.clear() }

    val matching = if (tab == HomeTab.Recent) listing.recents else listing.files
    val listed = when {
        folderBrowse != null -> folderBrowse.contents?.files.orEmpty()
        tab == HomeTab.Bookmarks -> remember(bookmarks) { bookmarks.map { it.file } }
        else -> matching
    }
    SideEffect(listed) { onListedFiles(listed) }
    val searchingLibrary = folderBrowse == null && tab == HomeTab.Library && query.isNotEmpty() && library.folders.isNotEmpty()
    LaunchedEffect(query, searchingLibrary) {
        if (searchingLibrary) {
            delay(300)
            onSearchLibrary()
        }
    }
    val searchesInside = searchEnabled && searchingLibrary && query.length >= 2
    SideEffect(query, searchesInside, library.files) {
        if (searchesInside) onSearchInside(query) else onStopSearch()
    }
    DisposableEffect(Unit) { onDispose(onStopSearch) }
    // Kept while a folder is open, so the library comes back where it was.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var restoredImage by remember { mutableStateOf<Uri?>(null) }
    if (folderBrowse != null) {
        FolderBrowser(folderBrowse, onBrowseBack, onBrowseRefresh, onBrowseSubfolder, onFile)
        return
    }
    val window = LocalWindowInfo.current.containerDpSize
    val landscape = window.width >= 480.dp && window.width > window.height
    var foldersOpen by rememberSaveable { mutableStateOf(false) }
    val filyOpen = LocalFilyOpen.current
    LaunchedEffect(filyOpen) {
        if (filyOpen) {
            toolsOpen = false
            foldersOpen = false
            confirmClear = false
            removingFolder = null
        }
    }
    val navItems = remember(tab, toolsOpen) {
        listOf(
            EzNavItem("Library", EzIcons.Folder, !toolsOpen && tab == HomeTab.Library) { toolsOpen = false; tab = HomeTab.Library },
            EzNavItem("Recent", EzIcons.History, !toolsOpen && tab == HomeTab.Recent) { toolsOpen = false; tab = HomeTab.Recent },
            EzNavItem("Bookmarks", EzIcons.BookmarkOutline, !toolsOpen && tab == HomeTab.Bookmarks) { toolsOpen = false; tab = HomeTab.Bookmarks },
            EzNavItem("Tools", EzIcons.Apps, toolsOpen) { picked.clear(); toolsOpen = true },
        )
    }
    val navPill = rememberNavPill(navItems)
    if (foldersOpen && !filyOpen) {
        EzControlSheet(onDismiss = { foldersOpen = false }) {
            Text(
                "Linked folders",
                RowGutter.padding(bottom = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            FolderManager(
                folders = library.folders,
                searchEnabled = searchEnabled,
                scanning = library.scanning,
                onAdd = onAddFolder,
                onSearchEnabled = onSearchEnabled,
                onRefresh = onRefresh,
                onRemove = { foldersOpen = false; removingFolder = it },
                onReconnect = onReconnectFolder,
            )
        }
    }
    val haptics = rememberHaptics()
    val hapticsOn = LocalHapticsEnabled.current
    val ezHaptics = rememberHaptics()
    fun setPicked(file: FileEntry, on: Boolean) {
        if (on) {
            if (file !in picked) picked.add(file)
        } else {
            picked.remove(file)
        }
    }
    fun toggle(file: FileEntry) {
        val on = file !in picked
        setPicked(file, on)
        ezHaptics.toggle(on)
    }
    fun longPress(file: FileEntry) {
        if (hapticsOn) haptics.longPress() 
        setPicked(file, file !in picked)
    }
    fun actionsFor(file: FileEntry) = FileRowActions(
        canPrint = file.kind.canPrint(),
        selectable = picked.size < MaxSharedFiles,
        onShare = { onShareFiles(listOf(file)) },
        onPrint = { onPrint(file) },
        onRemove = if (tab == HomeTab.Recent) ({ ezHaptics.confirm(); onRemoveRecent(file) }) else null,
        onCompress = {
            ArchiveHandoff.stageCompress(listOf(file.uri))
            onTools(LibraryTool.CompressZip)
        },
        onExtract = if (isArchiveName(file.name)) ({
            ArchiveHandoff.stageExtract(file.uri, file.name)
            onTools(LibraryTool.ExtractArchive)
        }) else null,
    )
    fun openPicked() {
        val file = picked.single()
        picked.clear()
        onFile(file)
    }
    val noFolders = library.folders.isEmpty()
    // The list scrolls under the floating button and the tab bar, and clears them at the end.
    var chromeHeight by remember { mutableStateOf(0) }
    val bottomClearance = if (landscape) 24.dp else with(LocalDensity.current) {
        if (chromeHeight > 0) chromeHeight.toDp() + 12.dp else PortraitClearance
    }
    val startClearance = if (landscape) 112.dp else 0.dp
    // Recent and Bookmarks stay as rows: their order and page details read better in a list.
    val gridShown = showAsGrid && tab == HomeTab.Library
    val columns = if (gridShown) ((window.width - startClearance) / 190.dp).toInt().coerceIn(2, 6) else 1
    val cardRows = remember(matching, columns) { if (columns > 1) matching.chunked(columns) else emptyList() }

    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    val fileCategory = listing.category
    val section = if (tab == HomeTab.Library) fileCategory.name else tab.name
    var previousSection by rememberSaveable { mutableStateOf(section) }
    var browseVisible by rememberSaveable { mutableStateOf(true) }
    var searchFocused by remember { mutableStateOf(false) }
    val searchRevealDistance = with(LocalDensity.current) { 24.dp.toPx() }
    // Full height of the search field and filter chips, kept while they are hidden.
    var browseHeight by remember { mutableStateOf(0) }
    val revealOnScroll = remember(listState, searchRevealDistance) {
        object : NestedScrollConnection {
            private var travel = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                if ((travel < 0f) != (available.y < 0f)) travel = 0f
                travel += available.y
                if (travel >= searchRevealDistance) {
                    browseVisible = true
                    travel = 0f
                } else if (
                    travel <= -searchRevealDistance && listState.canScrollBackward && listState.canScrollForward &&
                    // Hiding the bar gives the list its height. If the list would then fit, it snaps back to the top,
                    // the bar returns, and the drag flips it again and again: the chips flicker and get cut off.
                    scrollRange(listState.layoutInfo) > browseHeight
                ) {
                    browseVisible = false
                    travel = 0f
                }
                return Offset.Zero
            }
        }
    }
    val deepScroll by remember(listState, gridShown) { derivedStateOf { listState.firstVisibleItemIndex >= if (gridShown) 5 else 8 } }
    val atTop by remember(listState) { derivedStateOf { !listState.canScrollBackward } }
    val topVisible = deepScroll && picked.isEmpty() && !searchFocused
    val backToTop: () -> Unit = {
        browseVisible = true
        scope.launch {
            if (reducedMotion) listState.scrollToItem(0) else listState.animateScrollToItem(0)
        }
    }
    val lastViewedUri = when (tab) {
        HomeTab.Library -> lastViewed[fileCategory] ?: recentFiles.firstOrNull { entry ->
            fileCategory == LibraryCategory.All || fileCategory in libraryCategories(entry.name)
        }?.uri?.toString()
        HomeTab.Recent -> lastViewed[LibraryCategory.All] ?: recentFiles.firstOrNull()?.uri?.toString()
        HomeTab.Bookmarks -> lastViewed[LibraryCategory.All]
    }
    val historyId = remember(lastViewedUri) { lastViewedUri?.let { FileProgress.identity(it) } }
    val markedIndex = remember(historyId, matching) {
        if (historyId == null) -1 else matching.indexOfFirst { FileProgress.identity(it.uri.toString()) == historyId }
    }
    val markedUri = matching.getOrNull(markedIndex)?.uri
    val imageTab = tab == HomeTab.Library && fileCategory == LibraryCategory.Images
    val showFolderEmpty = tab == HomeTab.Library && noFolders && !library.scanning && matching.isEmpty() && query.isEmpty()
    val showError = tab == HomeTab.Library && library.error != null
    val showLimit = tab == HomeTab.Library && library.reachedLimit
    val showFolders = tab == HomeTab.Library && query.isEmpty() && library.folders.isNotEmpty()
    val folderRows = if (showFolders) 1 + library.folders.size else 0
    val imageStart = folderRows + 1 + (if (showError) 1 else 0) + (if (showLimit) 1 else 0)
    LaunchedEffect(section, imageTab, markedUri, query.isEmpty(), imageStart) {
        if (previousSection != section) {
            previousSection = section
            browseVisible = true
            if (tab == HomeTab.Bookmarks) searchFocused = false
            restoredImage = null
            if (!imageTab || query.isNotEmpty() || markedUri == null) listState.scrollToItem(0)
        }
        if (imageTab && query.isEmpty() && markedUri != null && restoredImage != markedUri) {
            listState.scrollToItem(imageStart + markedIndex / columns)
            restoredImage = markedUri
        }
    }
    val showingContentSearch = searchesInside && contentSearch.query == query
    val visibleHits = remember(contentSearch.hits, fileCategory) {
        contentSearch.hits.filter { fileCategory == LibraryCategory.All || fileCategory in libraryCategories(it.file.name) }
    }
    if (toolsOpen && !filyOpen) {
        Column(Modifier.fillMaxSize()) {
            ToolsPage(onTools, { toolsOpen = false }, Modifier.weight(1f).settleIn(lift = 14.dp))
            LibraryDock(navItems, onOpen, navPill, Modifier.padding(horizontal = EzSpacing.Gutter, vertical = 10.dp))
        }
        return
    }
    val backdrop = rememberFrostedBackdrop()
    Column(Modifier.fillMaxSize().imePadding()) {
        // The bar keeps its last count while it leaves, and its buttons stop working once nothing is selected.
        val shownCount = remember { intArrayOf(0) }
        if (picked.isNotEmpty()) shownCount[0] = picked.size
        AnimatedContent(
            targetState = picked.isNotEmpty(),
            transitionSpec = {
                (EzMotion.edgeEnter(reducedMotion, fromTop = true) togetherWith EzMotion.fadeExit(reducedMotion))
                    .using(if (reducedMotion) null else SizeTransform(clip = false))
            },
            label = "libraryBar",
        ) { selecting ->
            if (selecting) {
                SelectionBar(
                    count = shownCount[0].coerceAtLeast(picked.size),
                    onOpen = if (shownCount[0] == 1) ({ if (picked.size == 1) openPicked() }) else null,
                    onShare = { if (picked.isNotEmpty()) onShareFiles(picked.toList()) },
                    onClear = { picked.clear() },
                )
            } else {
                Header(
                    onSettings = onSettings.takeUnless { landscape },
                    onVoice = onFily,
                    compact = landscape,
                    onFolders = { foldersOpen = true }.takeIf { tab == HomeTab.Library },
                )
            }
        }
        if (tab != HomeTab.Bookmarks) {
            AnimatedVisibility(
                visible = browseVisible || atTop || searchFocused,
                modifier = Modifier.fillMaxWidth().padding(start = startClearance),
                enter = EzMotion.expandFromTop(reducedMotion),
                exit = EzMotion.collapseToTop(reducedMotion),
            ) {
                Column(Modifier.fillMaxWidth().onSizeChanged { if (it.height > 0) browseHeight = it.height }) {
                    LibrarySearch(
                        search, compact = landscape, modifier = RowGutter.padding(vertical = 4.dp),
                        onFocus = { searchFocused = it },
                    )
                    if (tab == HomeTab.Library) FilterRow(category, onCategory, compact = landscape)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.settleIn("$section|$gridShown", lift = 14.dp, onFirst = false) then backdrop.source(
                    Modifier.fillMaxSize().padding(start = startClearance).nestedScroll(revealOnScroll),
                ),
                contentPadding = PaddingValues(top = if (landscape) 4.dp else 12.dp, bottom = bottomClearance),
                verticalArrangement = Arrangement.spacedBy(if (landscape) 4.dp else 8.dp),
            ) {
                if (gridShown && fileCategory == LibraryCategory.All && query.isEmpty() && recentFiles.isNotEmpty()) {
                    item(key = "recent-strip", contentType = "strip") {
                        RecentStrip(recentFiles.take(RecentStripSize), onSeeAll = { tab = HomeTab.Recent }) { file, cardModifier ->
                            FileCard(
                                file = file,
                                isPicked = file in picked,
                                selecting = picked.isNotEmpty(),
                                onOpen = { onFile(file) },
                                onToggle = { toggle(file) },
                                onLongPress = { longPress(file) },
                                modifier = cardModifier,
                                previewHeight = 164.dp,
                            )
                        }
                    }
                }
                if (showFolders) {
                    item(key = "linked-folders-title", contentType = "section") {
                        LibraryHeading("Linked folders")
                    }
                    items(library.folders, key = { "linked:${it.uri}" }, contentType = { "folder" }) { folder ->
                        BrowseFolderRow(folder.name) {
                            picked.clear()
                            if (folder.access == FolderAccess.Reconnect) onReconnectFolder(folder.uri)
                            else onBrowseFolder(folder)
                        }
                    }
                }
                if (tab == HomeTab.Recent || (tab == HomeTab.Library && (!showFolders || matching.isNotEmpty()))) {
                    item(key = "list-title", contentType = "section") {
                        val title = when {
                            tab == HomeTab.Recent -> "Recent files"
                            query.isNotEmpty() -> "File names"
                            fileCategory == LibraryCategory.All -> "All files"
                            else -> fileCategory.label
                        }
                        if (tab == HomeTab.Library) LibraryHeading(
                            title = title,
                            count = if (matching.isEmpty()) null else matching.size.toString(),
                            busy = library.scanning,
                        ) {
                            BarIconButton(
                                if (showAsGrid) EzIcons.ListLines else EzIcons.Grid,
                                if (showAsGrid) "Show as list" else "Show as grid",
                                { showAsGrid = !showAsGrid },
                            )
                        } else SectionTitle(
                            title = title,
                            count = if (matching.isEmpty()) null else matching.size.toString(),
                            busy = library.scanning,
                            onClear = { confirmClear = true }.takeIf { tab == HomeTab.Recent && recentFiles.isNotEmpty() },
                            compact = landscape,
                        )
                    }
                }
                if (tab == HomeTab.Bookmarks) item(key = "bookmarks-title", contentType = "section") {
                    SectionTitle("Bookmarks", count = if (bookmarks.isEmpty()) null else bookmarks.size.toString(), compact = landscape)
                }
                if (showError) item(key = "error", contentType = "note") {
                    SearchNote(library.error.orEmpty(), warning = true)
                }
                if (showLimit) item(key = "limit", contentType = "note") {
                    SearchNote("Your folders are very large, so some files may not be listed. Open file still reaches them.")
                }
                if (tab == HomeTab.Bookmarks) {
                    if (bookmarks.isEmpty()) {
                        item("no-bookmarks") {
                            EmptyMessage("No bookmarks yet", "Bookmarks you add in documents appear here.", EzIcons.BookmarkOutline)
                        }
                    } else {
                        items(bookmarks, key = { it.key }, contentType = { "bookmark" }) { bookmark ->
                            FileRow(
                                file = bookmark.file,
                                detail = bookmark.page?.let { page ->
                                    listOfNotNull("Page ${page + 1}", bookmark.label, bookmark.snippet?.let { "\u201C$it\u201D" }).joinToString(" \u00B7 ")
                                },
                                isPicked = bookmark.file in picked,
                                selecting = picked.isNotEmpty(),
                                onOpen = { onBookmark(bookmark) },
                                onToggle = { toggle(bookmark.file) },
                                onLongPress = { longPress(bookmark.file) },
                                marked = historyId != null && FileProgress.identity(bookmark.file.uri.toString()) == historyId,
                                playback = if (bookmark.file.kind == DocumentKind.Video) {
                                    remember(bookmark.file.uri, playbackRevision) { playbackFor(bookmark.file) }
                                } else null,
                                modifier = if (reducedMotion) Modifier else Modifier.animateItem(placementSpec = EzMotion.defaultSpatial()),
                            )
                        }
                    }
                } else if (showFolderEmpty) {
                    item("no-folders", contentType = "card") { NoFoldersCard(onAddFolder, RowGutter) }
                } else if (tab == HomeTab.Library && matching.isEmpty() && library.scanning) {
                    item("loading") {
                        SearchNote(if (query.isEmpty()) "Loading library…" else "Searching linked folders…")
                        LinearProgressIndicator(RowGutter.fillMaxWidth(), color = EzColors.Primary)
                    }
                } else if (matching.isEmpty() && showingContentSearch && (visibleHits.isNotEmpty() || contentSearch.indexing)) {
                    item("no-name-matches") { SearchNote("No matching file names.") }
                } else if (matching.isEmpty() && !showFolders) {
                    item("empty") {
                        val title = when {
                            query.isNotEmpty() -> "No matching file names"
                            tab == HomeTab.Recent -> "No recent files"
                            noFolders -> "No folders added"
                            fileCategory == LibraryCategory.All -> "No files found"
                            else -> "No ${emptyNoun(fileCategory)} found"
                        }
                        val description = when {
                            query.isNotEmpty() -> "Try another name or category."
                            tab == HomeTab.Recent -> "Open a file to see it here."
                            noFolders -> "Add a folder to browse the files in it."
                            fileCategory == LibraryCategory.All -> "Your linked folders have no files yet."
                            else -> "Your linked folders have no ${emptyNoun(fileCategory)}."
                        }
                        EmptyMessage(title, description)
                    }
                } else if (matching.isNotEmpty() && columns > 1) {
                    items(cardRows, key = { "$section|cards|${it.first().uri}" }, contentType = { "cards" }) { row ->
                        Row(
                            RowGutter.fillMaxWidth().padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for (file in row) key(file.uri) {
                                FileCard(
                                    file = file,
                                    isPicked = file in picked,
                                    selecting = picked.isNotEmpty(),
                                    onOpen = { onFile(file) },
                                    onToggle = { toggle(file) },
                                    onLongPress = { longPress(file) },
                                    modifier = Modifier.weight(1f),
                                    actions = actionsFor(file),
                                    marked = file.uri == markedUri,
                                    playback = if (file.kind == DocumentKind.Video) {
                                        remember(file.uri, playbackRevision) { playbackFor(file) }
                                    } else null,
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                } else {
                    items(matching, key = { "$section|${it.uri}" }, contentType = { "file" }) { file ->
                        FileRow(
                            file = file,
                            isPicked = file in picked,
                            selecting = picked.isNotEmpty(),
                            onOpen = { onFile(file) },
                            onToggle = { toggle(file) },
                            onLongPress = { longPress(file) },
                            actions = actionsFor(file),
                            marked = file.uri == markedUri,
                            playback = if (file.kind == DocumentKind.Video) {
                                remember(file.uri, playbackRevision) { playbackFor(file) }
                            } else null,
                            modifier = if (reducedMotion) Modifier else Modifier.animateItem(fadeOutSpec = null, placementSpec = EzMotion.defaultSpatial()),
                        )
                    }
                }
                if (showingContentSearch) {
                    item("inside-files", contentType = "section") {
                        EzSectionPill(
                            "Inside files",
                            RowGutter,
                            count = visibleHits.size.takeIf { it > 0 }?.toString(),
                            compact = landscape,
                        )
                    }
                    if (contentSearch.indexing) item("indexing", contentType = "note") {
                        SearchNote("Indexing ${contentSearch.indexed} of ${contentSearch.total}")
                        LinearProgressIndicator(RowGutter.fillMaxWidth(), color = EzColors.Primary)
                    } else if (visibleHits.isEmpty()) item("no-inside", contentType = "note") {
                        SearchNote("No matches inside these files.")
                    }
                    items(visibleHits, key = { "inside|${it.file.uri}" }, contentType = { "snippet" }) { hit ->
                        val motion = if (reducedMotion) Modifier else Modifier.animateItem(fadeOutSpec = null, placementSpec = EzMotion.defaultSpatial())
                        ContentMatchRow(hit, onClick = { onFile(hit.file) }, modifier = RowGutter.then(motion))
                    }
                }
            }
            if (landscape) {
                LandscapeLibraryRail(navItems, onOpen, onSettings, Modifier.align(Alignment.CenterStart))
                if (topVisible) GlassIconButton(
                    EzIcons.ArrowUp, "Go to top", backToTop,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                )
            } else {
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { chromeHeight = it.height }
                        .navigationBarsPadding()
                        .padding(start = EzSpacing.Gutter, end = EzSpacing.Gutter, bottom = 10.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AnimatedVisibility(
                        visible = topVisible,
                        enter = EzMotion.edgeEnter(reducedMotion),
                        exit = EzMotion.edgeExit(reducedMotion),
                    ) { GlassIconButton(EzIcons.ArrowUp, "Go to top", backToTop) }
                    LibraryDock(navItems, onOpen, backdrop = backdrop, pill = navPill)
                }
            }
        }
    }

    if (confirmClear && !filyOpen) {
        EzDialog(
            onDismissRequest = { confirmClear = false },
            title = "Clear recent files?",
            text = "Your files stay in their original locations.",
            destructive = true,
            confirmText = "Clear",
            onConfirm = {
                confirmClear = false
                ezHaptics.confirm()
                onClear()
            },
            dismissText = "Cancel",
            onDismiss = { confirmClear = false },
        )
    }
    val folder = library.folders.firstOrNull { it.uri.toString() == removingFolder }
    if (folder != null && !filyOpen) {
        EzDialog(
            onDismissRequest = { removingFolder = null },
            title = "Remove ${folder.name}?",
            text = "Xfiles will stop listing this folder and give up access to it. Your files stay where they are.",
            destructive = true,
            confirmText = "Remove",
            onConfirm = {
                removingFolder = null
                ezHaptics.confirm()
                onRemoveFolder(folder.uri)
            },
            dismissText = "Keep",
            onDismiss = { removingFolder = null },
        )
    }
}


/**
 * How far a list can scroll in total, in pixels. When some items are not laid out, the list is longer
 * than the screen by at least a screen, so this reports [Int.MAX_VALUE].
 */
private fun scrollRange(info: LazyListLayoutInfo): Int {
    val items = info.visibleItemsInfo
    if (items.isEmpty()) return 0
    val first = items.first()
    val last = items.last()
    if (first.index > 0 || last.index < info.totalItemsCount - 1) return Int.MAX_VALUE
    val content = (last.offset + last.size + info.afterContentPadding) - (first.offset - info.beforeContentPadding)
    return content - info.viewportSize.height
}

/** The plural the empty message uses: "No PDFs found", "No spreadsheets found". */
private fun emptyNoun(category: LibraryCategory): String = when (category) {
    LibraryCategory.All -> "files"
    LibraryCategory.Pdf -> "PDFs"
    LibraryCategory.Docs -> "documents"
    LibraryCategory.Slides -> "slides"
    LibraryCategory.Sheets -> "spreadsheets"
    LibraryCategory.Books -> "books"
    LibraryCategory.Images -> "images"
    LibraryCategory.Media -> "audio or video"
    LibraryCategory.Text -> "text files"
    LibraryCategory.Code -> "code files"
    LibraryCategory.Data -> "data files"
    LibraryCategory.Archives -> "archives"
}

@Composable
private fun LibraryDock(
    items: List<EzNavItem>,
    onOpen: () -> Unit,
    pill: Animatable<Float, AnimationVector1D>,
    modifier: Modifier = Modifier,
    backdrop: FrostedBackdrop? = null,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        EzNavigationBar(items, Modifier.weight(1f), backdrop, pill)
        Box(Modifier.size(56.dp)) {
            if (backdrop != null) Box(backdrop.blur(Modifier.matchParentSize(), CircleShape))
            GlassIconButton(EzIcons.Plus, "Open file", onOpen, size = 56.dp)
        }
    }
}
