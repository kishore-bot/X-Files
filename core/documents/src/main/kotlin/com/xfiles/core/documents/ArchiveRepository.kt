package com.xfiles.core.documents

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.core.content.FileProvider
import com.xfiles.documents.archive.ArchiveEntry
import com.xfiles.documents.archive.ArchiveTree
import com.xfiles.engine.ffi.ArchiveSession
import com.xfiles.engine.ffi.NativeArchiveProgress
import com.xfiles.engine.ffi.ReadException
import com.xfiles.engine.ffi.openArchiveFd
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why an archive operation failed. The UI maps each reason to one message. */
enum class ArchiveError {
    /** Encrypted with a scheme the engine does not implement. */
    Encrypted,
    /** Encrypted with a supported scheme; a password is needed. */
    PasswordRequired,
    /** The password given does not open the entry. */
    WrongPassword,
    TooLarge, Unsafe, Malformed, Unsupported, Cancelled, Io,
}

class ArchiveException(val reason: ArchiveError, message: String) : Exception(message)

/** Progress of an extraction or copy. [fraction] is 0..1 and never goes backwards within a phase. */
data class ArchiveProgress(
    val phase: Phase,
    val bytesDone: Long,
    val bytesTotal: Long,
    val entriesDone: Int,
    val entriesTotal: Int,
) {
    enum class Phase { Decompressing, Copying, Done }

    val fraction: Float
        get() = when {
            bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
            entriesTotal > 0 -> (entriesDone.toFloat() / entriesTotal).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Engine access for the archive browser.
 *
 * Every engine call runs on [lane], a two-thread IO lane, so a large
 * extraction cannot starve page previews. Each operation opens its own
 * session on a fresh descriptor, so sessions never share a file offset, and
 * each session is closed when its operation ends.
 *
 * Passwords are passed per call and never stored here. The caller decides how
 * long to keep one (the browser keeps it for its session only).
 *
 * Every failure reaches the caller as an [ArchiveException]: a full or removed
 * drive and a provider that took its access back are as ordinary as a bad ZIP.
 */
@Singleton
class ArchiveRepository @Inject constructor(@ApplicationContext private val context: Context) {

    private val lane = Dispatchers.IO.limitedParallelism(2)

    /** Cache cleanup outlives any one ViewModel, so it runs on its own scope. */
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** For each folder of an opened entry, the folder its archive is in, when that archive was itself opened from one. */
    private val openedFrom = ConcurrentHashMap<String, String>()

    init {
        // Start-up sweep: anything left in the single-entry cache belongs to an earlier run.
        cleanup.launch { File(context.cacheDir, OPEN_FOLDER).deleteRecursively() }
    }

    /** Builds the folder tree: entries are read on [lane], the tree is built on Default. */
    suspend fun index(uri: Uri): ArchiveTree {
        val records = entries(uri)
        return withContext(Dispatchers.Default) { ArchiveTree.build(records) }
    }

    suspend fun entries(uri: Uri): List<ArchiveEntry> = withContext(lane) {
        archiveErrors {
            openSession(uri).use { session ->
                session.entries().map {
                    ArchiveEntry(it.path, it.size.toLong(), it.compressedSize.toLong(), it.isDir, it.encrypted, it.modifiedDos.toInt())
                }
            }
        }
    }

    /**
     * Extracts [paths] into [staging], emitting [ArchiveProgress.Phase.Decompressing]
     * updates about every 120 ms. Cancelling the collector cancels the native
     * work at its next check point and waits for it to stop before returning.
     */
    fun extractToStaging(
        uri: Uri,
        paths: List<String>,
        staging: File,
        password: String? = null,
    ): Flow<ArchiveProgress> = channelFlow {
        val session = withContext(lane) { archiveErrors { openSession(uri) } }
        try {
            coroutineScope {
                val poller = launch {
                    while (true) {
                        send(session.progress().toModel(ArchiveProgress.Phase.Decompressing))
                        delay(POLL_MILLIS)
                    }
                }
                val worker = async(lane) {
                    // Return expected failures so the child does not cancel the scope before await can handle them.
                    try {
                        session.extract(paths, staging.absolutePath, password)
                        null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failure.toArchive()
                    }
                }
                try {
                    worker.await()?.let { throw it }
                } catch (cancelled: CancellationException) {
                    session.cancel()
                    withContext(NonCancellable) { worker.join() }
                    throw cancelled
                } finally {
                    poller.cancel()
                }
            }
        } finally {
            session.close()
        }
    }

    /**
     * Extracts [paths] to a cache staging folder, then copies them into the
     * folder the user picked with OpenDocumentTree. Staging is removed afterwards.
     */
    fun exportToTree(
        uri: Uri,
        paths: List<String>,
        treeUri: Uri,
        password: String? = null,
    ): Flow<ArchiveProgress> = channelFlow {
        val staging = File(context.cacheDir, "archive-stage/${System.nanoTime()}")
        try {
            extractToStaging(uri, paths, staging, password).collect { send(it) }
            archiveErrors { copyStagingToTree(staging, treeUri) { send(it) } }
            send(ArchiveProgress(ArchiveProgress.Phase.Done, 0, 0, 0, 0))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { staging.deleteRecursively() }
        }
    }

    /**
     * Extracts one entry into the app cache and returns a `content://` URI for
     * the reader. The cache holds one file at a time, plus the archives it was
     * opened through: the one at [uri] may be such an entry itself, and it is
     * read here and again when the reader goes back to it.
     */
    suspend fun openEntry(uri: Uri, path: String, password: String? = null): Uri {
        val relative = safeRelative(path) ?: throw ArchiveException(ArchiveError.Unsafe, "$path is not a safe name")
        val cache = File(context.cacheDir, OPEN_FOLDER)
        // Named after the entry, so the same file keeps its address and with it the saved reading position.
        val name = folderName(uri, path)
        val folder = File(cache, name)
        val source = uri.pathSegments.firstOrNull(openedFrom::containsKey)
        try {
            withContext(Dispatchers.IO) {
                folder.deleteRecursively()
                folder.mkdirs()
            }
            extractToStaging(uri, listOf(path), folder, password).collect { }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() }
            throw failure
        }
        openedFrom[name] = source.orEmpty()
        val kept = generateSequence(name) { openedFrom[it]?.ifEmpty { null } }.toSet()
        withContext(Dispatchers.IO) {
            cache.listFiles()?.filter { it.name !in kept }?.forEach(File::deleteRecursively)
        }
        openedFrom.keys.retainAll(kept)
        return archiveErrors {
            FileProvider.getUriForFile(context, "${context.packageName}$PROVIDER_SUFFIX", File(folder, relative.joinToString("/")))
        }
    }

    private fun folderName(uri: Uri, path: String): String =
        MessageDigest.getInstance("SHA-256").digest("$uri\n$path".encodeToByteArray())
            .take(12).joinToString("") { "%02x".format(it) }

    /**
     * Removes the single-entry cache without blocking the caller. Called when
     * the browser's ViewModel is cleared, i.e. when the reader leaves the archive.
     */
    fun releaseOpenCache() {
        openedFrom.clear()
        cleanup.launch { File(context.cacheDir, OPEN_FOLDER).deleteRecursively() }
    }

    private suspend fun copyStagingToTree(staging: File, treeUri: Uri, emit: suspend (ArchiveProgress) -> Unit) {
        withContext(lane) {
            val resolver = context.contentResolver
            val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            val folders = HashMap<String, Uri>().apply { put("", root) }
            val entries = staging.walkTopDown().drop(1).toList()
            val bytesTotal = entries.filter(File::isFile).sumOf(File::length)
            var bytesDone = 0L
            entries.forEachIndexed { index, file ->
                currentCoroutineContext().ensureActive()
                val relative = file.relativeTo(staging).invariantSeparatorsPath
                val parts = relative.split('/')
                var parentPath = ""
                var parentUri = root
                for (folder in if (file.isDirectory) parts else parts.dropLast(1)) {
                    val folderPath = if (parentPath.isEmpty()) folder else "$parentPath/$folder"
                    parentUri = folders[folderPath] ?: DocumentsContract.createDocument(
                        resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, folder,
                    )?.also { folders[folderPath] = it } ?: throw ArchiveException(ArchiveError.Io, "Could not create $folder")
                    parentPath = folderPath
                }
                if (file.isDirectory) return@forEachIndexed
                val target = DocumentsContract.createDocument(
                    resolver, parentUri, "application/octet-stream", parts.last(),
                ) ?: throw ArchiveException(ArchiveError.Io, "Could not create ${parts.last()}")
                try {
                    resolver.openOutputStream(target)?.use { output ->
                        file.inputStream().use { input ->
                            val buffer = ByteArray(COPY_BUFFER)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                bytesDone += read
                                emit(ArchiveProgress(ArchiveProgress.Phase.Copying, bytesDone, bytesTotal, index, entries.size))
                            }
                        }
                    } ?: throw ArchiveException(ArchiveError.Io, "Could not write ${parts.last()}")
                } catch (failure: Throwable) {
                    // Do not leave a half-written file behind when the copy stops.
                    runCatching { DocumentsContract.deleteDocument(resolver, target) }
                    throw failure
                }
            }
        }
    }

    private suspend fun openSession(uri: Uri): ArchiveSession {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw ArchiveException(ArchiveError.Io, "The archive could not be opened.")
        try {
            val seekable = runCatching { Os.lseek(descriptor.fileDescriptor, 0, OsConstants.SEEK_CUR) }.isSuccess
            if (seekable) return openArchiveFd(descriptor.detachFd())

            val temp = File.createTempFile("archive-provider-", ".tmp", context.cacheDir)
            try {
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(COPY_BUFFER)
                        var size = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            size += read
                            if (size > 2L * 1024 * 1024 * 1024) {
                                throw ArchiveException(ArchiveError.TooLarge, "The archive exceeds the staging limit.")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                val fd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                return fd.use { openArchiveFd(it.detachFd()) }
            } finally {
                temp.delete()
            }
        } finally {
            runCatching { descriptor.close() }
        }
    }

    /** Runs [block] so that whatever goes wrong in it, except being cancelled, is an [ArchiveException]. */
    private inline fun <T> archiveErrors(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw failure.toArchive()
    }

    private fun Exception.toArchive(): ArchiveException {
        val reason = when (this) {
            is ArchiveException -> return this
            is ReadException.UnsupportedEncryption -> ArchiveError.Encrypted
            is ReadException.PasswordRequired -> ArchiveError.PasswordRequired
            is ReadException.WrongPassword -> ArchiveError.WrongPassword
            is ReadException.LimitExceeded -> ArchiveError.TooLarge
            is ReadException.Malformed -> ArchiveError.Malformed
            is ReadException.UnsupportedFormat -> ArchiveError.Unsupported
            is ReadException.Cancelled -> ArchiveError.Cancelled
            else -> ArchiveError.Io
        }
        return ArchiveException(reason, message ?: reason.name)
    }

    private fun NativeArchiveProgress.toModel(phase: ArchiveProgress.Phase) = ArchiveProgress(
        phase = phase,
        bytesDone = bytesDone.toLong(),
        bytesTotal = bytesTotal.toLong(),
        entriesDone = entriesDone.toInt(),
        entriesTotal = entriesTotal.toInt(),
    )

    companion object {
        /** Matches the engine's per-call cap; larger selections must be split by the caller. */
        const val MAX_BATCH_ENTRIES = 20_000
        const val POLL_MILLIS = 120L
        const val COPY_BUFFER = 64 * 1024
        const val OPEN_FOLDER = "archive-open"
        const val PROVIDER_SUFFIX = ".archivecache"

        /** Same rules as the engine: no empty, `.`, `..`, backslash or drive parts. */
        fun safeRelative(path: String): List<String>? {
            if (path.isEmpty() || path.contains('\\') || path.contains(':') || path.contains('\u0000')) return null
            val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty() || parts.any { it == ".." }) return null
            return parts
        }
    }
}
