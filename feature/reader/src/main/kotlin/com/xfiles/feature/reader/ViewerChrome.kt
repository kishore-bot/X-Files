package com.xfiles.feature.reader

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * The reader's top and bottom bars as the viewer between them sees them: whether they show, and the single tap
 * that hides them or brings them back, as in the video player. [toggle] does nothing while the bars must stay.
 */
internal data class ViewerChrome(val visible: Boolean = true, val toggle: () -> Unit = {})

/** Viewers whose own gestures consume taps (PDF pages, pictures, web pages) call [ViewerChrome.toggle] themselves. */
internal val LocalViewerChrome = compositionLocalOf { ViewerChrome() }

/**
 * Reports a single tap that nothing inside acted on. It watches the final pass without consuming, so buttons,
 * links, cells and text selection keep their gestures. A drag, a long press, a second finger, or a touch that
 * stops a fling is not a tap.
 */
internal fun Modifier.onViewerTap(onTap: () -> Unit): Modifier = pointerInput(onTap) {
    val slop = viewConfiguration.touchSlop
    val longPress = viewConfiguration.longPressTimeoutMillis
    awaitPointerEventScope {
        var down: PointerInputChange? = null
        while (true) {
            val changes = awaitPointerEvent(PointerEventPass.Final).changes
            val change = changes.first()
            val start = down
            when {
                changes.size > 1 -> down = null
                change.changedToDownIgnoreConsumed() -> down = change.takeUnless { it.isConsumed }
                start == null -> Unit
                change.changedToUpIgnoreConsumed() -> {
                    if (!change.isConsumed && change.uptimeMillis - start.uptimeMillis < longPress) onTap()
                    down = null
                }
                (change.position - start.position).getDistance() > slop -> down = null
            }
        }
    }
}
