package com.xfiles.documents

import com.xfiles.documents.code.SourceCodeExtensions
import com.xfiles.documents.code.SourceCodeFileNames

enum class DocumentKind {
    Text,
    Image,
    Pdf,
    Document,
    Audio,
    Video,
    Unknown,
}

/** ZIP, TAR, gzip (a .tar.gz or a single gzipped file) and 7z: what the engine's archive browser reads. */
fun isArchiveName(name: String): Boolean = when (name.substringAfterLast('.', "").lowercase()) {
    "zip", "tar", "tgz", "gz", "7z" -> true
    else -> false
}

val MarkdownExtensions = setOf("md", "markdown", "mdown", "mkd", "mdx")

fun documentKindFromName(name: String): DocumentKind = when (val extension = name.substringAfterLast('.', "").lowercase()) {
    "txt", "text", "csv", "tsv", "log", "json" -> DocumentKind.Text
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "heif", "heic", "avif", "ico" -> DocumentKind.Image
    "pdf" -> DocumentKind.Pdf
    "doc", "docx", "docm", "dotx", "dotm", "xls", "xlsx", "xlsm", "xltx", "ppt", "pptx", "pptm",
    "ppsx", "potx", "epub", "zip", "tar", "tgz", "gz", "7z", "rtf", "odt", "ott", "ods", "odp", "html", "htm" -> DocumentKind.Document
    "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus" -> DocumentKind.Audio
    "mp4", "mkv", "webm", "mov", "avi", "m4v" -> DocumentKind.Video
    else -> if (extension in MarkdownExtensions || extension in SourceCodeExtensions || name.lowercase() in SourceCodeFileNames) {
        DocumentKind.Text
    } else {
        DocumentKind.Unknown
    }
}

/** Structured text sent with an application/ MIME type; the name's extension, when present, still decides first. */
private val TEXT_MIMES = setOf(
    "application/json", "application/xml", "application/yaml", "application/x-yaml", "application/toml",
    "application/sql", "application/javascript", "application/x-javascript", "application/x-sh",
)

/** Legacy binary Office (OLE/CFB compound files), macro-enabled and template types, and other packaged documents. */
private val DOCUMENT_MIMES = setOf(
    "application/msword", "application/x-ole-storage", "application/x-cfb", "application/cdfv2",
    "application/x-zip-compressed", "application/xhtml+xml", "application/rtf", "application/epub+zip",
)
private const val OFFICE_MIME_PREFIX = "application/vnd.ms-"
private const val OPEN_DOCUMENT_MIME_PREFIX = "application/vnd.oasis.opendocument."
private const val OOXML_MIME_PREFIX = "application/vnd.openxmlformats-officedocument."

fun documentKind(name: String, mimeType: String?): DocumentKind {
    val mime = mimeType?.substringBefore(';')?.lowercase().orEmpty()
    val namedKind = documentKindFromName(name)
    return when {
        mime == "application/pdf" -> DocumentKind.Pdf
        mime.startsWith("image/") -> DocumentKind.Image
        mime.startsWith("audio/") -> DocumentKind.Audio
        mime.startsWith("video/") -> DocumentKind.Video
        namedKind != DocumentKind.Unknown -> namedKind
        mime.startsWith("text/") || mime in TEXT_MIMES -> DocumentKind.Text
        mime in DOCUMENT_MIMES || mime.startsWith(OFFICE_MIME_PREFIX) ||
            mime.startsWith(OPEN_DOCUMENT_MIME_PREFIX) || mime.startsWith(OOXML_MIME_PREFIX) -> DocumentKind.Document
        else -> DocumentKind.Unknown
    }
}
