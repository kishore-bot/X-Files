package com.xfiles.feature.library

import androidx.compose.animation.core.animate
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.xfiles.design.EzMotion
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/**
 * Slides the search field and the filter chips away with the [list], and back when it is pulled down. The bar and
 * the list only move: the list keeps its size, so no frame lays it out again and its content follows the finger.
 */
@Stable
internal class BrowseBarState(private val list: LazyListState) : NestedScrollConnection {
    private var height by mutableIntStateOf(0)
    /** 0 while the bar is shown, and minus its height while it is hidden. */
    private var shift by mutableFloatStateOf(0f)
    /** A new drag ends a slide that is still running. */
    private var turn = 0
    var reducedMotion = false

    /** Where the bar and the list start. Read these only while placing, never while composing. */
    val barTop: Int get() = shift.roundToInt()
    val listTop: Int get() = height + barTop

    fun resize(value: Int) {
        if (value == height) return
        val hidden = height > 0 && shift <= -height
        height = value
        shift = if (hidden) -value.toFloat() else shift.coerceAtLeast(-value.toFloat())
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y == 0f || height == 0) return Offset.Zero
        turn++
        val before = shift
        val lowest = if (available.y < 0f) maxOf(-height.toFloat(), before - below()) else -height.toFloat()
        shift = (before + available.y).coerceIn(lowest, 0f)
        return Offset(0f, shift - before)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        settle()
        return Velocity.Zero
    }

    suspend fun show() = slideTo(0f)

    /** At the end of the list the bar would push the last rows off the screen, however the list got there. */
    suspend fun hideAtEnd() {
        snapshotFlow { height > 0 && !list.isScrollInProgress && !list.canScrollForward && list.canScrollBackward }
            .collectLatest { atEnd -> if (atEnd) slideTo(-height.toFloat()) }
    }

    /** Never stops halfway, except in a list that moved just far enough to show its last rows. */
    private suspend fun settle() {
        if (!list.canScrollForward && !list.canScrollBackward) return
        slideTo(if (!list.canScrollForward || shift < -height / 2f) -height.toFloat() else 0f)
    }

    private suspend fun slideTo(target: Float) {
        val mine = ++turn
        if (shift == target) return
        if (reducedMotion) {
            shift = target
            return
        }
        animate(shift, target, animationSpec = EzMotion.fastSpatial()) { value, _ ->
            if (turn == mine) shift = value.coerceIn(-height.toFloat(), 0f)
        }
    }

    /** How much of the list is still under the screen's lower edge. */
    private fun below(): Float {
        if (list.canScrollForward) return Float.MAX_VALUE
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return 0f
        return (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset + listTop).coerceAtLeast(0).toFloat()
    }
}
