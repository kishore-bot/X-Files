package com.xfiles.feature.reader

import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

@Immutable
internal data class ReaderColors(
    val page: Color,
    val text: Color,
    val secondary: Color,
    val link: Color,
    val grid: Color,
    val header: Color,
    val selection: Color,
    val match: Color,
    val currentMatch: Color,
    val matchText: Color,
    val dark: Boolean = false,
) {
    fun selectionColors() = TextSelectionColors(selection, selection.copy(alpha = 0.28f))
}

private val LightReader = ReaderColors(
    page = Color(0xFFFCFDFF), text = Color(0xFF17202E), secondary = Color(0xFF55637A),
    link = Color(0xFF174C9C), grid = Color(0xFF7C8BA1), header = Color(0xFFE9F1FB),
    selection = Color(0xFF1F5FBF), match = Color(0xFFFFE6A7), currentMatch = Color(0xFFFFC852),
    matchText = Color(0xFF2C1B00),
)

private val DarkReader = ReaderColors(
    page = Color(0xFF10151F), text = Color(0xFFEEF3FA), secondary = Color(0xFFB4C0D2),
    link = Color(0xFFAAC9FF), grid = Color(0xFF6F7F97), header = Color(0xFF1D2737),
    selection = Color(0xFF8FC1FF), match = Color(0xFF654400), currentMatch = Color(0xFFFFC75C),
    matchText = Color(0xFF231500), dark = true,
)

private val SepiaReader = LightReader.copy(
    page = Color(0xFFF4ECD8), text = Color(0xFF3B2F22), secondary = Color(0xFF67523B),
    link = Color(0xFF26477E), grid = Color(0xFF827057), header = Color(0xFFE8DAC0),
    selection = Color(0xFF79442F),
)

internal val LocalReaderColors = compositionLocalOf { LightReader }

internal fun PageStyle.readerColors(darkApp: Boolean): ReaderColors = when (this) {
    PageStyle.Standard -> if (darkApp) DarkReader else LightReader
    PageStyle.Original -> LightReader.copy(page = Color.White, text = Color(0xFF161616))
    PageStyle.Dark -> DarkReader
    PageStyle.Sepia -> SepiaReader
}

internal fun PageStyle.articleColors(darkApp: Boolean): ReaderColors {
    val base = readerColors(darkApp)
    return when {
        this == PageStyle.Sepia -> base
        base.dark -> base.copy(
            page = Color(0xFF17191D), text = Color(0xFFE4E7ED), secondary = Color(0xFFB0B8C5),
            link = Color(0xFF8ACAF3), grid = Color(0xFF4A5463), header = Color(0xFF232831),
        )
        else -> base.copy(
            page = Color(0xFFFCFDFE), text = Color(0xFF202732), secondary = Color(0xFF525E6E),
            link = Color(0xFF175A89), grid = Color(0xFFADB8C5), header = Color(0xFFEDF2F7),
        )
    }
}

/** Keep authored ink when it is readable. Otherwise move its tone toward a readable tone. */
internal fun readableInk(ink: Color, background: Color, minimum: Float = 4.5f): Color {
    val base = background.luminance()
    fun contrast(color: Color): Float {
        val value = color.compositeOver(background).luminance()
        return (maxOf(value, base) + 0.05f) / (minOf(value, base) + 0.05f)
    }
    if (contrast(ink) >= minimum) return ink
    val endpoint = if (contrast(Color.Black) >= contrast(Color.White)) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(8) {
        val mid = (low + high) / 2f
        if (contrast(lerp(ink, endpoint, mid)) >= minimum) high = mid else low = mid
    }
    return lerp(ink, endpoint, high)
}
