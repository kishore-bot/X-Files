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

fun isMarkdownDocument(name: String, mimeType: String? = null): Boolean =
    name.trimEnd().substringAfterLast('.', "").lowercase() in MarkdownExtensions ||
        mimeType?.substringBefore(';')?.trim()?.lowercase() in MARKDOWN_MIMES

private val MARKDOWN_MIMES = setOf("text/markdown", "text/x-markdown", "application/markdown", "application/x-markdown")

private val markdownHeading = Regex("""^ {0,3}(#{1,6})[ \t]+\S""")

/** Some providers save or share a Markdown document as plain text. Inspect a bounded prefix. */
fun looksLikeMarkdown(text: String): Boolean {
    var headings = 0
    var hasSubheading = false
    var hasMarkup = false
    var fence: Char? = null
    for (line in text.take(24_000).lineSequence().take(120)) {
        val body = line.trimStart()
        val marker = body.firstOrNull()?.takeIf { body.startsWith("```") || body.startsWith("~~~") }
        if (fence != null) {
            if (marker == fence) fence = null
            continue
        }
        markdownHeading.find(line)?.let { heading ->
            headings++
            hasSubheading = hasSubheading || heading.groupValues[1].length > 1
        }
        fence = marker
        hasMarkup = hasMarkup || "\\[" in line || "{=tex}" in line || "**" in line ||
            "](" in line || marker != null || body.startsWith("| ")
        if (headings > 0 && (hasMarkup || (headings > 1 && hasSubheading))) return true
    }
    return false
}

fun documentKindFromName(name: String): DocumentKind = when (val extension = name.trimEnd().substringAfterLast('.', "").lowercase()) {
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
) + MARKDOWN_MIMES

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
