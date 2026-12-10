package com.xfiles.documents

import kotlin.test.Test
import kotlin.test.assertEquals

class DocumentKindTest {
    @Test
    fun recognizesReaderFormatsIgnoringCase() {
        assertEquals(DocumentKind.Pdf, documentKindFromName("notes.backup.PDF"))
        assertEquals(DocumentKind.Text, documentKindFromName("notes.md"))
        assertEquals(DocumentKind.Image, documentKindFromName("photo.JPEG"))
        assertEquals(DocumentKind.Document, documentKindFromName("archive.zip"))
        assertEquals(DocumentKind.Audio, documentKindFromName("album.FLAC"))
    }

    @Test
    fun opensTarGzipAndSevenZipArchives() {
        for (name in listOf("backup.tar", "backup.TAR.GZ", "backup.tgz", "notes.txt.gz", "photos.7z", "bundle.zip")) {
            assertEquals(true, isArchiveName(name), name)
            assertEquals(DocumentKind.Document, documentKindFromName(name), name)
        }
        assertEquals(false, isArchiveName("report.pdf"))
    }

    @Test
    fun handlesUnknownAndMissingExtensions() {
        assertEquals(DocumentKind.Unknown, documentKindFromName("archive.unsupported"))
        assertEquals(DocumentKind.Unknown, documentKindFromName("pdf"))
        assertEquals(DocumentKind.Unknown, documentKindFromName("untitled."))
    }

    @Test
    fun acceptsProviderMimeTypesAndFallsBackToFilename() {
        assertEquals(DocumentKind.Pdf, documentKind("download", "application/pdf"))
        assertEquals(DocumentKind.Document, documentKind("article.html", "text/html"))
        assertEquals(DocumentKind.Text, documentKind("download", "text/plain; charset=utf-8"))
        assertEquals(DocumentKind.Image, documentKind("photo.png", "application/octet-stream"))
    }

    @Test
    fun recognizesMarkdownReportedAsPlainText() {
        assertEquals(true, isMarkdownDocument("Notes.MD "))
        assertEquals(true, isMarkdownDocument("download.txt", "text/markdown; charset=utf-8"))
        assertEquals(DocumentKind.Text, documentKind("download", "application/markdown"))
        assertEquals(true, looksLikeMarkdown("# Gradient\n\n## Formula\n\n\\[ x^2 \\]"))
        assertEquals(false, looksLikeMarkdown("Meeting notes\n\nReview the budget on Thursday."))
        assertEquals(false, looksLikeMarkdown("# First shell comment\n# Second shell comment\necho ready"))
        assertEquals(false, looksLikeMarkdown("```python\n# First comment\n## Second comment\n```"))
    }
}
