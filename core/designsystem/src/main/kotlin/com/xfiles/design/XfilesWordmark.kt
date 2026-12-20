package com.xfiles.design

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

/** The app name as a logo: a blue X, then "files", both heavy and tightly spaced. */
@Composable
fun XfilesWordmark(style: TextStyle, modifier: Modifier = Modifier) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = EzColors.Primary)) { append("X") }
            append("files")
        },
        modifier = modifier,
        style = style.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.03).em),
        color = EzColors.Text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
