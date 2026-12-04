package com.xfiles.feature.reader

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xfiles.design.EzColors
import com.xfiles.design.EzIcons
import com.xfiles.design.EzShapes
import com.xfiles.design.glassPanel
import kotlinx.coroutines.delay

private const val HINT_PREFS = "reader_hints"
private const val SEEN_TAP_TO_HIDE = "seen_tap_to_hide"

/**
 * A once-ever pill telling the reader that a single tap hides the top and bottom bars, since nothing on screen
 * announces the gesture. It appears the first time a file that can hide its bars is open, lingers a few seconds,
 * then fades; opening another such file later does not bring it back.
 */
@Composable
internal fun TapToHideHint(canHide: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(HINT_PREFS, Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(canHide) {
        if (canHide && !prefs.getBoolean(SEEN_TAP_TO_HIDE, false)) {
            prefs.edit().putBoolean(SEEN_TAP_TO_HIDE, true).apply()
            show = true
            delay(3_200)
            show = false
        }
    }
    AnimatedVisibility(
        visible = show,
        enter = slideInVertically { -it / 2 } + fadeIn(),
        exit = slideOutVertically { -it / 2 } + fadeOut(),
        modifier = modifier,
    ) {
        Row(
            Modifier.glassPanel(EzShapes.Pill).padding(horizontal = 16.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(EzIcons.Fullscreen, null, tint = MaterialTheme.colorScheme.primary)
            Text("Tap to hide the bars", style = MaterialTheme.typography.bodyMedium, color = EzColors.Text)
        }
    }
}
