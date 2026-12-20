package com.xfiles.feature.reader.domain

import android.content.Context
import com.xfiles.documents.structure.DocumentParts
import com.xfiles.documents.structure.SlideShape
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Media a slide can play: a file extracted to the cache, or a URL to stream. */
internal sealed interface SlideMedia {
    val audio: Boolean

    data class Stream(val url: String, override val audio: Boolean) : SlideMedia

    data class Local(val file: File, override val audio: Boolean) : SlideMedia
}

/**
 * Makes a shape's media playable. Linked media is streamed by URL. Embedded media is copied out of the
 * presentation and cached by content. Part paths are only unique within one presentation.
 */
internal class ResolveSlideMediaUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    // Keep only the current deck's path index. A second tap can reuse the published file
    // without decompressing the media again, even if the first tap was cancelled during IO.
    private val lock = Mutex()
    private var owner: DocumentParts? = null
    private val files = mutableMapOf<String, File>()

    suspend operator fun invoke(shape: SlideShape, parts: DocumentParts?): SlideMedia = withContext(Dispatchers.IO) {
        val path = shape.media ?: throw IOException("This shape has no media")
        if (shape.mediaExternal) return@withContext SlideMedia.Stream(path, shape.mediaAudio)
        val reader = parts ?: throw IOException("This presentation's media can't be read")
        val file = lock.withLock {
            if (owner !== reader) {
                files.clear()
                owner = reader
            }
            files[path]?.takeIf { it.isFile && it.length() > 0L }
                ?: extract(reader, path).also { files[path] = it }
        }
        SlideMedia.Local(file, shape.mediaAudio)
    }

    private suspend fun extract(reader: DocumentParts, path: String): File {
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val extension = path.substringAfterLast('/').substringAfterLast('.', "bin").lowercase().take(5)
        val bytes = reader.read(path)
        if (bytes.isEmpty()) throw IOException("Empty presentation media")
        val file = File(dir, "${sha256(bytes)}.$extension")
        if (!file.isFile || file.length() != bytes.size.toLong()) {
            val partial = File.createTempFile("media-", ".part", dir)
            try {
                partial.writeBytes(bytes)
                if (!partial.renameTo(file) && (!file.isFile || file.length() != bytes.size.toLong())) {
                    throw IOException("Cannot cache presentation media")
                }
            } finally {
                partial.delete()
            }
        }
        return file
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val CACHE_DIR = "slide-media"
    }
}
