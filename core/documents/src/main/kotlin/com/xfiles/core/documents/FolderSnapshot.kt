package com.xfiles.core.documents

import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import android.util.Log
import com.xfiles.documents.documentKind
import java.io.FileNotFoundException
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Private metadata for a fast library launch. Provider permissions are checked by the caller. */
internal class FolderSnapshot(private val file: AtomicFile) {
    private var cached: Saved? = null

    data class Saved(
        val names: Map<Uri, String> = emptyMap(),
        val files: List<FileEntry> = emptyList(),
        val reachedLimit: Boolean = false,
        /** Folders the last scan could not read, such as those on a removed SD card. */
        val unread: Set<Uri> = emptySet(),
    )

    fun read(): Saved = cached ?: readDisk().also { cached = it }

    private fun readDisk(): Saved = try {
        val saved = JSONObject(file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        if (saved.getInt("version") != VERSION) Saved() else {
            val roots = saved.getJSONArray("folders")
            val entries = saved.getJSONArray("files")
            Saved(
                names = buildMap {
                    for (index in 0 until roots.length()) {
                        val row = roots.getJSONObject(index)
                        put(Uri.parse(row.getString("uri")), row.getString("name"))
                    }
                },
                files = buildList {
                    for (index in 0 until entries.length()) {
                        val row = entries.getJSONObject(index)
                        val uri = Uri.parse(row.getString("uri"))
                        if (uri.scheme != "content" || !DocumentsContract.isTreeUri(uri) || uri.pathSegments.size < 4) continue
                        val name = row.getString("name")
                        val mime = if (row.has("mime")) row.getString("mime") else null
                        add(FileEntry(
                            uri, name, documentKind(name, mime),
                            row.optLong("size", -1).takeIf { it >= 0 },
                            row.optLong("modified", -1).takeIf { it >= 0 },
                            mime,
                        ))
                    }
                },
                reachedLimit = saved.optBoolean("reachedLimit"),
                unread = buildSet {
                    for (index in 0 until roots.length()) {
                        val row = roots.getJSONObject(index)
                        if (row.optBoolean("unread")) add(Uri.parse(row.getString("uri")))
                    }
                },
            )
        }
    } catch (_: FileNotFoundException) {
        Saved()
    } catch (error: IOException) {
        Log.w(TAG, "Could not read library snapshot", error)
        Saved()
    } catch (error: JSONException) {
        Log.w(TAG, "Could not decode library snapshot", error)
        Saved()
    }

    fun write(library: FolderLibrary) {
        val roots = JSONArray()
        val unread = library.folders.filter { it.access == FolderAccess.Retry }.mapTo(HashSet()) { it.uri }
        library.folders.forEach {
            roots.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("unread", it.uri in unread))
        }
        val entries = JSONArray()
        library.files.forEach { entry ->
            entries.put(JSONObject().put("uri", entry.uri.toString()).put("name", entry.name)
                .put("mime", entry.mimeType).put("size", entry.sizeBytes).put("modified", entry.modifiedAt))
        }
        val bytes = JSONObject().put("version", VERSION).put("folders", roots).put("files", entries)
            .put("reachedLimit", library.reachedLimit).toString().toByteArray(Charsets.UTF_8)
        try {
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
                cached = Saved(library.folders.associate { it.uri to it.name }, library.files, library.reachedLimit, unread)
            } catch (failure: Throwable) {
                file.failWrite(output)
                throw failure
            }
        } catch (error: IOException) {
            Log.w(TAG, "Could not save library snapshot", error)
        }
    }

    private companion object {
        const val TAG = "XfilesFolders"
        const val VERSION = 1
    }
}
