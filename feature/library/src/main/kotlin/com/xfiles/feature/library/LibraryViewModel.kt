package com.xfiles.feature.library

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xfiles.core.documents.ConversionRepository
import com.xfiles.core.documents.DocumentRepository
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.FolderAccess
import com.xfiles.core.documents.FolderChild
import com.xfiles.core.documents.FolderDirectory
import com.xfiles.core.documents.FolderLibrary
import com.xfiles.core.documents.FolderRepository
import com.xfiles.core.documents.LibraryContentSearch
import com.xfiles.core.documents.LibrarySearchRepository
import com.xfiles.core.documents.LinkedFolder
import com.xfiles.core.documents.PrintRequest
import com.xfiles.core.documents.canPrint
import com.xfiles.documents.DocumentKind
import com.xfiles.documents.library.LibraryCategory
import com.xfiles.documents.library.libraryCategories
import com.xfiles.documents.search.FileNameIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the library lists for the current query: [recents] matches (the opening
 * history, ranked by name), and [files] matches from the chosen folders, also
 * narrowed to the selected category. Both are best match first, or in their
 * original order for a blank query.
 */
data class LibraryListing(
    val category: LibraryCategory = LibraryCategory.All,
    val recents: List<FileEntry> = emptyList(),
    val files: List<FileEntry> = emptyList(),
)

data class LibraryFolderBrowse(
    val title: String,
    val contents: FolderDirectory? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val documents: DocumentRepository,
    private val progress: com.xfiles.core.documents.FileProgress,
    private val folders: FolderRepository,
    private val search: LibrarySearchRepository,
    private val conversions: ConversionRepository,
) : ViewModel() {
    val recents = documents.recents
    val lastViewed = progress.lastViewed
    val playbackRevision = progress.playbackRevision
    fun playback(file: FileEntry) = progress.playback(file.uri.toString())
    private val printRequests = Channel<PrintRequest>(Channel.BUFFERED)
    /** Print previews ready for the system print screen, or refusals to show; collected while the library is shown. */
    val prints = printRequests.receiveAsFlow()
    private var printJob: Job? = null
    private val mutableRecentsLoaded = MutableStateFlow(false)
    /** True once the first recents read finished; the launch screen reports fully drawn on it. */
    val recentsLoaded = mutableRecentsLoaded.asStateFlow()
    val bookmarks = documents.bookmarks
    private val mutableLibrary = MutableStateFlow(FolderLibrary(scanning = true))
    val library = mutableLibrary.asStateFlow()
    private val mutableFolderBrowse = MutableStateFlow<LibraryFolderBrowse?>(null)
    val folderBrowse = mutableFolderBrowse.asStateFlow()
    private data class BrowseLocation(val title: String, val folder: FolderChild?, val hiddenAbove: Boolean)
    private var browsedRoot: LinkedFolder? = null
    private val browsePath = ArrayList<BrowseLocation>()
    private var browseJob: Job? = null
    private val mutableContentSearch = MutableStateFlow(LibraryContentSearch())
    val contentSearch = mutableContentSearch.asStateFlow()
    private val mutableSearchEnabled = MutableStateFlow(false)
    val searchEnabled = mutableSearchEnabled.asStateFlow()
    private var scan: Job? = null
    private var lastDiscovery: Long? = null
    /** How long the last discovery counts as recent; shorter when a folder could not be read. */
    private var discoveryInterval = SEARCH_DISCOVERY_INTERVAL
    /** A discovery pass is still owed: one was asked for, or started and has not finished. */
    private var discoveryPending = false
    private var queryJob: Job? = null
    private var indexJob: Job? = null
    private var indexingSnapshot: FolderLibrary? = null
    private var clearIndexJob: Job? = null
    private var refreshBeforeQuery = false

    private val query = MutableStateFlow("")
    private val mutableCategory = MutableStateFlow(LibraryCategory.entries.firstOrNull { it.name == progress.read("library", "category") } ?: LibraryCategory.All)
    /** The selected filter chip. */
    val category = mutableCategory.asStateFlow()
    private val mutableTabRequest = MutableStateFlow<String?>(null)
    /** A bottom tab Fily asked for ("Library", "Recent"); the screen shows it once, then clears the request. */
    val tabRequest = mutableTabRequest.asStateFlow()

    fun requestTab(name: String?) {
        mutableTabRequest.value = name
    }

    /**
     * Files Xfiles has no viewer for (app caches, unfinished downloads) are left out; Tidy up still counts them.
     * Names are indexed once per list change (on a background dispatcher), not once per keystroke.
     */
    private val fileCorpus: Flow<Corpus> = corpus(library.map { found -> found.files.filter { it.kind != DocumentKind.Unknown } })
    private val recentCorpus: Flow<Corpus> = corpus(documents.recents)

    /** The lists for the query and filter; ranked off the main thread so big libraries stay smooth. */
    val listing: StateFlow<LibraryListing> = combine(query, mutableCategory, fileCorpus, recentCorpus) { q, c, files, recent ->
        LibraryListing(
            category = c,
            recents = recent.matching(q, LibraryCategory.All),
            files = files.matching(q, c),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, LibraryListing())

    init {
        viewModelScope.launch {
            documents.loadRecents()
            mutableRecentsLoaded.value = true
        }
        loadSavedLibrary()
    }

    fun refresh() = discoverFiles()
    fun refreshOnReturn() {
        if (scan?.isActive != true) loadSavedLibrary()
        if (browsedRoot != null) refreshOpenFolder()
        if (recentsLoaded.value) viewModelScope.launch { documents.loadRecents() }
    }

    /** The saved list has no files of a new folder yet, so linking one is followed by a discovery pass. */
    fun addFolder(uri: Uri, replacing: Uri? = null) = loadSavedLibrary {
        mutableLibrary.value = mutableLibrary.value.copy(scanning = true, error = null)
        folders.link(uri, replacing)
        lastDiscovery = null
        discoveryPending = true
    }

    fun removeFolder(uri: Uri) = loadSavedLibrary {
        folders.unlink(uri)
        if (browsedRoot?.uri == uri) closeFolder()
        lastDiscovery = null
    }

    /** Browse never needs discovery. A new library search can reuse a recent discovery pass. */
    fun refreshLibraryForSearch() {
        if (hasRecentDiscovery()) return
        if (scan?.isActive == true) {
            discoveryPending = true
            return
        }
        discoverFiles()
    }

    private fun hasRecentDiscovery(): Boolean =
        lastDiscovery?.let { SystemClock.elapsedRealtime() - it < discoveryInterval } == true

    fun openFolder(folder: LinkedFolder) {
        browsedRoot = folder
        browsePath.clear()
        browsePath.add(BrowseLocation(folder.name, null, hiddenAbove = false))
        loadOpenFolder()
    }

    fun openSubfolder(folder: FolderChild) {
        val current = mutableFolderBrowse.value?.contents ?: return
        if (folder !in current.folders || browsePath.any { it.folder?.id == folder.id }) return
        browsePath.add(BrowseLocation(folder.name, folder, current.hidesMedia))
        loadOpenFolder()
    }

    fun backFromFolder() {
        if (browsePath.size <= 1) closeFolder() else {
            browsePath.removeAt(browsePath.lastIndex)
            loadOpenFolder()
        }
    }

    fun closeFolder() {
        browseJob?.cancel()
        browsedRoot = null
        browsePath.clear()
        mutableFolderBrowse.value = null
    }

    fun refreshOpenFolder() = loadOpenFolder(mutableFolderBrowse.value?.contents)

    private fun loadOpenFolder(previous: FolderDirectory? = null) {
        val root = browsedRoot ?: return
        val location = browsePath.last()
        browseJob?.cancel()
        mutableFolderBrowse.value = LibraryFolderBrowse(location.title, previous)
        browseJob = viewModelScope.launch {
            mutableFolderBrowse.value = try {
                LibraryFolderBrowse(location.title, folders.browse(root.uri, location.folder, location.hiddenAbove), loading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                LibraryFolderBrowse(location.title, loading = false, error = "Reconnect this folder in Linked folders.")
            } catch (_: Exception) {
                LibraryFolderBrowse(location.title, loading = false, error = "This folder could not be opened. Try refreshing it.")
            }
        }
    }

    fun clearRecents() {
        viewModelScope.launch { documents.clearRecents() }
    }

    fun removeRecent(file: FileEntry) {
        viewModelScope.launch { documents.removeRecent(file) }
    }

    /** Lays [file] out as a plain PDF off the main thread, then sends it to [prints]. */
    fun print(file: FileEntry) {
        if (!file.kind.canPrint() || printJob?.isActive == true) return
        printJob = viewModelScope.launch {
            val request = try {
                PrintRequest.Ready(conversions.printable(file, password = null), file.name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PrintRequest.Failed("This file can't be printed. Open it first, then try again.")
            }
            printRequests.send(request)
        }
    }

    fun setQuery(value: String) {
        query.value = value.trim()
    }

    fun setCategory(value: LibraryCategory) {
        mutableCategory.value = value
        progress.write("library", "category", value.name)
        if (value != LibraryCategory.All && library.value.folders.isNotEmpty()) refreshLibraryForSearch()
    }

    /** Files shared into Xfiles beyond the first one: they go to Recent, so they can be opened from the library. */
    fun receiveShared(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            for (uri in uris) {
                try {
                    documents.remember(documents.describe(uri))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Not readable any more: skip it.
                }
            }
        }
    }

    fun setSearchEnabled(enabled: Boolean) {
        mutableSearchEnabled.value = enabled
        if (enabled) {
            if (hasRecentDiscovery()) refreshSearchIndex(library.value) else refreshLibraryForSearch()
            return
        }
        stopSearch()
        indexJob?.cancel()
        clearIndexJob = viewModelScope.launch { clearSearchIndex() }
    }

    fun searchInside(query: String) {
        stopSearch()
        val snapshot = library.value
        if (!searchEnabled.value || query.length < 2) return
        if (refreshBeforeQuery && !snapshot.scanning) refreshSearchIndex(snapshot)
        queryJob = viewModelScope.launch {
            delay(240)
            try {
                search.search(query, snapshot.files) { result -> mutableContentSearch.value = result }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("XfilesLibrary", "File content search failed", error)
                mutableContentSearch.value = LibraryContentSearch(query = query)
            } catch (error: LinkageError) {
                Log.e("XfilesLibrary", "Rust search unavailable", error)
                mutableContentSearch.value = LibraryContentSearch(query = query)
            }
        }
    }

    fun stopSearch() {
        queryJob?.cancel()
        queryJob = null
        mutableContentSearch.value = LibraryContentSearch()
    }

    suspend fun clearSearchFromSettings() {
        clearIndexJob?.join()
        val active = indexJob
        active?.cancel()
        active?.join()
        search.clear()
        refreshBeforeQuery = true
    }

    private suspend fun clearSearchIndex() {
        try {
            search.clear()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("XfilesLibrary", "Could not clear content search index", error)
        } catch (error: LinkageError) {
            Log.e("XfilesLibrary", "Rust search unavailable", error)
        }
    }

    private fun refreshSearchIndex(snapshot: FolderLibrary, prune: Boolean = false) {
        if (!searchEnabled.value || (!prune && indexJob?.isActive == true && indexingSnapshot == snapshot)) return
        indexJob?.cancel()
        indexingSnapshot = snapshot
        refreshBeforeQuery = false
        indexJob = viewModelScope.launch {
            clearIndexJob?.join()
            try {
                search.refresh(snapshot.files, prune = prune)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("XfilesLibrary", "File content indexing failed", error)
            } catch (error: LinkageError) {
                Log.e("XfilesLibrary", "Rust search unavailable", error)
            }
        }
    }

    private fun loadSavedLibrary(change: (suspend () -> Unit)? = null) {
        scan?.cancel()
        scan = viewModelScope.launch {
            mutableLibrary.value = try {
                change?.invoke()
                folders.savedLibrary()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableLibrary.value.copy(scanning = false, error = "The folder could not be updated. Try selecting it again.")
            }
            // A folder that could not be read may be back, such as one on an SD card.
            val unread = library.value.folders.any { it.access == FolderAccess.Retry }
            // After a failure the message stays on screen; a pass that is still owed runs on the next load.
            if (library.value.error == null && (discoveryPending || (unread && !hasRecentDiscovery()))) {
                scan = null
                discoverFiles()
            }
        }
    }

    private fun discoverFiles() {
        // Cleared only at the end, so a pass cut short by a folder change runs again after it.
        discoveryPending = true
        scan?.cancel()
        scan = viewModelScope.launch {
            mutableLibrary.value = mutableLibrary.value.copy(scanning = true, error = null)
            val snapshot = try {
                folders.scan()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableLibrary.value.copy(scanning = false, error = "The folder could not be updated. Try selecting it again.")
            }
            mutableLibrary.value = snapshot
            lastDiscovery = SystemClock.elapsedRealtime()
            discoveryInterval = if (snapshot.error == null) SEARCH_DISCOVERY_INTERVAL else FAILED_DISCOVERY_INTERVAL
            discoveryPending = false
            refreshSearchIndex(snapshot, prune = snapshot.error == null && !snapshot.reachedLimit)
        }
    }

    private class Corpus(val entries: List<FileEntry>, val index: FileNameIndex, val categories: List<Set<LibraryCategory>>) {
        fun matching(query: String, category: LibraryCategory): List<FileEntry> {
            val order = index.search(query)
            if (category == LibraryCategory.All) return order.map { entries[it] }
            return order.filter { category in categories[it] }.map { entries[it] }
        }
    }

    private fun corpus(source: Flow<List<FileEntry>>): Flow<Corpus> = source
        .distinctUntilChanged()
        .map { entries ->
            Corpus(
                entries = entries,
                index = FileNameIndex(entries.map { it.name }),
                categories = entries.map { libraryCategories(it.name) },
            )
        }

    private companion object {
        const val SEARCH_DISCOVERY_INTERVAL = 5 * 60 * 1000L
        const val FAILED_DISCOVERY_INTERVAL = 30 * 1000L
    }
}
