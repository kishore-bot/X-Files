package com.xfiles.feature.reader

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.text.SubtitleParser
import com.xfiles.documents.media.AviHeader

/** Media3's own extractors, with the header of AVI files corrected on the way in; see [AviHeader]. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MediaExtractorsFactory : ExtractorsFactory {
    private val media3 = DefaultExtractorsFactory()

    @Deprecated("Deprecated in Media3, which still calls it.")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean) =
        apply { media3.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory) =
        apply { media3.setSubtitleParserFactory(subtitleParserFactory) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int) =
        apply { media3.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean) = apply { media3.setParseHagcMetadata(parseHagcMetadata) }

    override fun createExtractors(): Array<Extractor> = media3.createExtractors().corrected()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        media3.createExtractors(uri, responseHeaders).corrected()

    private fun Array<Extractor>.corrected(): Array<Extractor> =
        Array(size) { index -> this[index].let { if (it is AviExtractor) PaddedAviExtractor(it) else it } }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class PaddedAviExtractor(private val avi: AviExtractor) : Extractor by avi {
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        avi.read(
            object : ForwardingExtractorInput(input) {
                override fun readFully(target: ByteArray, offset: Int, length: Int) {
                    super.readFully(target, offset, length)
                    if (AviHeader.isHeaderBody(target, offset, length)) AviHeader.countPadding(target, offset, length)
                }
            },
            seekPosition,
        )

    override fun getSniffFailureDetails() = avi.sniffFailureDetails

    override fun getUnderlyingImplementation(): Extractor = avi
}
