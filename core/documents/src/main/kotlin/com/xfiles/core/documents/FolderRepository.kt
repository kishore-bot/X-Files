package com.xfiles.core.documents

import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import com.xfiles.documents.DocumentKind
import com.xfiles.documents.documentKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray

enum class FolderAccess { Available, Reconnect, Retry }

data class LinkedFolder(val uri: Uri, val name: String, val access: FolderAccess = FolderAccess.Available)

data class FolderLibrary(
    val folders: List<LinkedFolder> = emptyList(),
    val files: List<FileEntry> = emptyList(),
    val scanning: Boolean = false,
    val reachedLimit: Boolean = false,
    val error: String? = null,
)

data class FolderChild internal constructor(val id: String, val name: String)

data class FolderDirectory(
    val folders: List<FolderChild>,
    val files: List<FileEntry>,
    val reachedLimit: Boolean,
    val hidesMedia: Boolean,
)

@Singleton
class FolderRepository @Inject constructor(@ApplicationContext context: Context) {
    private val resolver = context.contentResolver
    private val storage = context.getSystemService(StorageManager::class.java)
    private val preferences = context.getSharedPreferences("library_folders", Context.MODE_PRIVATE)
    private val snapshot = FolderSnapshot(AtomicFile(File(context.filesDir, "library-folders.json")))
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val browseIo = Dispatchers.IO.limitedParallelism(1)
    private var lastScan: Pair<Long, FolderLibrary>? = null

    suspend fun link(uri: Uri, replacing: Uri? = null): Unit = withContext(io) {
        require(DocumentsContract.isTreeUri(uri))
        val stored = linkedUris()
        require(uri in stored || (replacing != null && replacing in stored) || stored.size < MAX_FOLDERS) { "Too many folders" }
        // Write lets Tidy up delete a duplicate the user confirmed; keep read-only when the picker gave only that.
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (replacing != null && replacing != uri) unlink(replacing)
        saveUris((linkedUris() + uri).distinct())
        val name = try {
            rootName(DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)), folderName(uri))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (name != null) preferences.edit().putString("name:$uri", name).apply()
    }

    suspend fun unlink(uri: Uri) = withContext(io) {
        saveUris(linkedUris().filterNot { it == uri })
        preferences.edit().remove("name:$uri").apply()
        val saved = snapshot.read()
        val removedTree = treeKey(uri)
        val remainingFiles = saved.files.filterNot { treeKey(it.uri) == removedTree }
        if (uri in saved.names || remainingFiles.size != saved.files.size) {
            snapshot.write(FolderLibrary(
                folders = (saved.names - uri).map { (tree, name) ->
                    LinkedFolder(tree, name, if (tree in saved.unread) FolderAccess.Retry else FolderAccess.Available)
                },
                files = remainingFiles,
                reachedLimit = saved.reachedLimit && remainingFiles.isNotEmpty(),
            ))
        }
        try {
            val granted = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                (if (granted?.isWritePermission == true) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            resolver.releasePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // The provider may already have revoked access.
        }
    }

    /** Restores names and metadata from disk without querying the linked providers. */
    suspend fun savedLibrary(): FolderLibrary = withContext(io) {
        val stored = snapshot.read()
        val grants = readableTrees()
        val folders = linkedUris().map { tree ->
            val name = stored.names[tree] ?: preferences.getString("name:$tree", null) ?: folderName(tree)
            val access = when (tree) {
                !in grants -> FolderAccess.Reconnect
                in stored.unread -> FolderAccess.Retry
                else -> FolderAccess.Available
            }
            LinkedFolder(tree, name, access)
        }
        val visible = folders.filter { it.access == FolderAccess.Available }.mapTo(HashSet()) { treeKey(it.uri) }
        FolderLibrary(
            folders,
            stored.files.filter { treeKey(it.uri) in visible },
            reachedLimit = stored.reachedLimit && visible.isNotEmpty(),
        )
    }

    /** Lists immediate children of the selected folder. Only the full library scan walks descendants. */
    suspend fun browse(tree: Uri, folder: FolderChild?, hiddenAbove: Boolean): FolderDirectory = withContext(browseIo) {
        if (tree !in linkedUris() || tree !in readableTrees()) throw SecurityException("Folder access was removed")
        val id = folder?.id ?: DocumentsContract.getTreeDocumentId(tree)
        val children = readChildren(tree, id, MAX_SCAN_ENTRIES, hashSetOf(id))
        val hidesMedia = hiddenAbove || children.noMedia
        FolderDirectory(
            children.folders.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
            children.files.filter { !hidesMedia || it.kind !in MEDIA_KINDS }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
            reachedLimit = children.read == MAX_SCAN_ENTRIES,
            hidesMedia = hidesMedia,
        )
    }

    suspend fun scan(reuseRecent: Boolean = false): FolderLibrary = PerformanceTrace.onLane(
        "XfilesFolderScan", "XfilesFolderQueue", io,
    ) {
        if (reuseRecent) {
            lastScan?.let { (completed, result) ->
                if (SystemClock.elapsedRealtime() - completed < RECENT_SCAN_MS) return@onLane result
            }
        }
        val folders = mutableListOf<LinkedFolder>()
        val found = LinkedHashMap<String, FileEntry>()
        var remaining = MAX_SCAN_ENTRIES
        val missing = mutableSetOf<Uri>()
        val grants = readableTrees()
        for (tree in linkedUris()) {
            currentCoroutineContext().ensureActive()
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
            val fallback = folderName(tree)
            if (tree !in grants) {
                folders.add(LinkedFolder(tree, fallback, FolderAccess.Reconnect))
                continue
            }
            var name = fallback
            try {
                val root = try {
                    rootName(rootUri, fallback)
                } catch (_: FileNotFoundException) {
                    null
                }
                if (root == null) {
                    if (volumeAvailable(tree, rootId)) missing.add(tree)
                    else folders.add(LinkedFolder(tree, fallback, FolderAccess.Retry))
                    continue
                }
                name = root
                val entries = LinkedHashMap<String, FileEntry>()
                if (remaining > 0) remaining = scanFolder(tree, rootId, entries, remaining)
                entries.forEach { (id, file) -> found.putIfAbsent(id, file) }
                folders.add(LinkedFolder(tree, name))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                folders.add(LinkedFolder(tree, name, FolderAccess.Reconnect))
            } catch (_: Exception) {
                folders.add(LinkedFolder(tree, name, FolderAccess.Retry))
            }
        }

        missing.forEach { unlink(it) }
        val error = "Some folders could not be read. Retry or reconnect the affected folders."
            .takeIf { folders.any { it.access != FolderAccess.Available } }
        val result = FolderLibrary(
            folders, found.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
            reachedLimit = remaining == 0, error = error,
        )
        lastScan = if (result.error == null) SystemClock.elapsedRealtime() to result else null
        // Also after a partial scan: the files that were found must still be listed when the app comes back.
        snapshot.write(result)
        PerformanceTrace.counter("XfilesFolderFiles", result.files.size.toLong())
        result
    }

    private fun readableTrees(): Set<Uri> =
        resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri }

    private fun treeKey(uri: Uri): Pair<String?, String> = uri.authority to DocumentsContract.getTreeDocumentId(uri)

    private fun folderName(tree: Uri): String =
        DocumentsContract.getTreeDocumentId(tree).substringAfterLast('/').substringAfterLast(':').ifBlank { "Folder" }

    private fun volumeAvailable(tree: Uri, rootId: String): Boolean {
        if (tree.authority != "com.android.externalstorage.documents") return true
        val volumeId = rootId.substringBefore(':')
        return storage?.storageVolumes.orEmpty().any { volume ->
            val matches = if (volumeId == "primary" || volumeId == "home") volume.isPrimary
            else volume.uuid.equals(volumeId, ignoreCase = true)
            matches && volume.state in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
        }
    }

    private fun rootName(uri: Uri, fallback: String): String? {
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val result = PerformanceTrace.section("XfilesProviderRoot") {
            resolver.query(uri, columns, null, null, null)
        }
        if (result != null) {
            return result.use { cursor ->
                if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                    throw IOException("Folder provider unavailable")
                }
                if (!cursor.moveToFirst()) return@use null
                val mimeColumn = cursor.getColumnIndex(Document.COLUMN_MIME_TYPE)
                val mime = if (mimeColumn >= 0) cursor.getString(mimeColumn) else null
                if (mime == null) throw IOException("Folder provider did not report a document type")
                if (mime != Document.MIME_TYPE_DIR) return@use null
                val nameColumn = cursor.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                if (nameColumn >= 0) cursor.getString(nameColumn).orEmpty().ifBlank { fallback } else fallback
            }
        }
        // DocumentsProvider can swallow FileNotFoundException from query(). A path lookup can report
        // it explicitly. Providers without path support remain in the retry state.
        PerformanceTrace.section("XfilesProviderPath") { DocumentsContract.findDocumentPath(resolver, uri) }
        throw IOException("Folder provider unavailable")
    }

    private suspend fun scanFolder(
        tree: Uri,
        rootId: String,
        files: MutableMap<String, FileEntry>,
        budget: Int,
    ): Int {
        // Each queued folder carries whether a .nomedia above it hides its pictures, videos and audio.
        val queue = ArrayDeque<Pair<String, Boolean>>()
        val visited = HashSet<String>()
        visited.add(rootId)
        queue.add(rootId to false)
        var remaining = budget
        while (queue.isNotEmpty() && remaining > 0) {
            currentCoroutineContext().ensureActive()
            val (folderId, hiddenAbove) = queue.removeFirst()
            val children = readChildren(tree, folderId, remaining, visited)
            remaining -= children.read
            // A .nomedia folder (WhatsApp stickers, app caches) hides its media here and below, as in the phone's gallery.
            val hidesMedia = hiddenAbove || children.noMedia
            children.folders.forEach { queue.add(it.id to hidesMedia) }
            for (entry in children.files) {
                val id = DocumentsContract.getDocumentId(entry.uri)
                if (hidesMedia && entry.kind in MEDIA_KINDS) continue
                files.putIfAbsent("${tree.authority}:$id", entry)
            }
        }
        return remaining
    }

    private data class Children(
        val folders: List<FolderChild>,
        val files: List<FileEntry>,
        val noMedia: Boolean,
        val read: Int,
    )

    private suspend fun readChildren(tree: Uri, folderId: String, limit: Int, visited: MutableSet<String>): Children {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
        val result = PerformanceTrace.section("XfilesProviderChildren") {
            resolver.query(children, CHILD_COLUMNS, null, null, null)
        } ?: throw IOException("Folder provider unavailable")
        val folders = ArrayList<FolderChild>()
        val files = ArrayList<FileEntry>()
        var noMedia = false
        var read = 0
        result.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                throw IOException("Folder provider unavailable")
            }
            while (read < limit && cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                read++
                val id = cursor.getString(0) ?: continue
                if (!visited.add(id)) continue
                val name = cursor.getString(1) ?: continue
                if (name.equals(".nomedia", ignoreCase = true)) noMedia = true
                if (name.startsWith('.')) continue
                val mime = cursor.getString(2)
                if (mime == Document.MIME_TYPE_DIR) {
                    folders.add(FolderChild(id, name))
                } else if (cursor.getInt(3) and Document.FLAG_VIRTUAL_DOCUMENT == 0) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    val size = if (cursor.isNull(4)) null else cursor.getLong(4)
                    val modified = if (cursor.isNull(5)) null else cursor.getLong(5)
                    files.add(FileEntry(uri, name, documentKind(name, mime), size, modified, mime))
                }
            }
        }
        return Children(folders, files, noMedia, read)
    }

    /**
     * The pictures in the same folder as [file] when that folder lies inside a linked tree; null when it does not
     * (or the provider refuses). Not recursive. Stops at [limit] entries and checks cancellation per child.
     */
    suspend fun imagesBeside(file: Uri, limit: Int): List<FileEntry>? = withContext(io) {
        if (file.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
        val docId = try {
            DocumentsContract.getDocumentId(file)
        } catch (_: IllegalArgumentException) {
            return@withContext null
        }
        val tree = linkedUris().firstOrNull { it.authority == file.authority && insideTree(docId, DocumentsContract.getTreeDocumentId(it)) }
            ?: return@withContext null
        val root = DocumentsContract.getTreeDocumentId(tree)
        val slash = docId.lastIndexOf('/')
        val parentId = if (slash >= 0) docId.substring(0, slash) else root
        try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            val images = ArrayList<FileEntry>()
            resolver.query(children, CHILD_COLUMNS, null, null, null)?.use { cursor ->
                while (images.size < limit && cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    if (mime == Document.MIME_TYPE_DIR || cursor.getInt(3) and Document.FLAG_VIRTUAL_DOCUMENT != 0) continue
                    val kind = documentKind(name, mime)
                    if (kind != DocumentKind.Image) continue
                    val size = if (cursor.isNull(4)) null else cursor.getLong(4)
                    val modified = if (cursor.isNull(5)) null else cursor.getLong(5)
                    images.add(FileEntry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, kind, size, modified))
                }
            }
            images
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Whether document [docId] is the tree [root] or lies below it. Tree roots such as "primary:" end in a colon. */
    private fun insideTree(docId: String, root: String): Boolean = when {
        docId == root -> true
        root.endsWith(':') || root.endsWith('/') -> docId.startsWith(root)
        else -> docId.startsWith("$root/")
    }

    /** Whether any folder is linked; cheap, no scan. */
    suspend fun hasFolders(): Boolean = withContext(io) { linkedUris().isNotEmpty() }

    private fun linkedUris(): List<Uri> {
        val values = try {
            JSONArray(preferences.getString("trees", "[]"))
        } catch (_: org.json.JSONException) {
            return emptyList()
        }
        return buildList {
            for (index in 0 until minOf(values.length(), MAX_FOLDERS)) {
                val uri = Uri.parse(values.optString(index))
                if (uri.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(uri)) add(uri)
            }
        }
    }

    private fun saveUris(uris: List<Uri>) {
        lastScan = null
        val values = JSONArray()
        uris.forEach { values.put(it.toString()) }
        preferences.edit().putString("trees", values.toString()).apply()
    }

    private companion object {
        const val RECENT_SCAN_MS = 2_000L
        const val MAX_FOLDERS = 20
        const val MAX_SCAN_ENTRIES = 6000
        val MEDIA_KINDS = setOf(DocumentKind.Image, DocumentKind.Video, DocumentKind.Audio)
        val CHILD_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
