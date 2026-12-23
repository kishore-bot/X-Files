package com.xfiles.design

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment

/** Follows Android's Remove animations preference. */
val LocalReducedMotion = staticCompositionLocalOf { false }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object EzMotion {
    internal val standard = MotionScheme.standard()
    private val expressive = MotionScheme.expressive()

    fun <T> fastSpatial(): FiniteAnimationSpec<T> = standard.fastSpatialSpec()
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = standard.defaultSpatialSpec()
    fun <T> emphasis(): FiniteAnimationSpec<T> = expressive.fastSpatialSpec()

    fun <T> fastEffects(): FiniteAnimationSpec<T> = standard.fastEffectsSpec()
    fun <T> defaultEffects(): FiniteAnimationSpec<T> = standard.defaultEffectsSpec()

    /** Apple-style springs: no fixed duration, so a new touch mid-flight keeps the current velocity. */
    fun <T> smooth(): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, 420f)
    fun <T> snappy(): FiniteAnimationSpec<T> = spring(0.85f, 600f)
    fun <T> bouncy(): FiniteAnimationSpec<T> = spring(0.6f, 800f)
    fun <T> interactive(): FiniteAnimationSpec<T> = spring(0.9f, 1200f)

    fun fadeEnter(reduced: Boolean): EnterTransition =
        if (reduced) EnterTransition.None else fadeIn(fastEffects())

    fun fadeExit(reduced: Boolean): ExitTransition =
        if (reduced) ExitTransition.None else fadeOut(fastEffects())

    fun edgeEnter(reduced: Boolean, fromTop: Boolean = false): EnterTransition =
        if (reduced) EnterTransition.None else fadeEnter(false) + slideInVertically(fastSpatial()) {
            if (fromTop) -it / 6 else it / 6
        }

    fun edgeExit(reduced: Boolean, toTop: Boolean = false): ExitTransition =
        if (reduced) ExitTransition.None else fadeExit(false) + slideOutVertically(fastSpatial()) {
            if (toTop) -it / 6 else it / 6
        }

    fun expandFromTop(reduced: Boolean): EnterTransition =
        if (reduced) EnterTransition.None
        else expandVertically(defaultSpatial(), expandFrom = Alignment.Top) + fadeEnter(false)

    fun collapseToTop(reduced: Boolean): ExitTransition =
        if (reduced) ExitTransition.None
        else shrinkVertically(fastSpatial(), shrinkTowards = Alignment.Top) + fadeExit(false)

    /**
     * Push: the new screen slides in over the full width while the old one drifts 30% back and dims. Screens are
     * transparent over one shared wallpaper, so the old one is clipped at the new one's edge: both follow the same
     * spring and never overlap. [forward] is 1 left to right and -1 right to left. The clip box shrinks towards
     * the edge the old screen keeps, which must also be the container's content alignment.
     */
    fun screenPush(forward: Int, reduced: Boolean): ContentTransform {
        if (reduced) return EnterTransition.None togetherWith ExitTransition.None
        return slideInHorizontally(ScreenOffset) { forward * it } togetherWith
            slideOutHorizontally(ScreenOffset) { -forward * it * 3 / 10 } +
            shrinkHorizontally(ScreenSize, shrinkTowards = keptEdge(forward)) +
            fadeOut(smooth(), targetAlpha = 0.6f)
    }

    /** Pop: [screenPush] played backwards. */
    fun screenPop(forward: Int, reduced: Boolean): ContentTransform =
        if (reduced) EnterTransition.None togetherWith ExitTransition.None
        else pop(forward, ScreenOffset, ScreenSize, smooth())

    /** Pop under a back swipe. The gesture sets the progress, so linear time keeps the screen under the finger. */
    fun screenSwipeBack(forward: Int, reduced: Boolean): ContentTransform =
        if (reduced) EnterTransition.None togetherWith ExitTransition.None
        else pop(forward, SwipeOffset, SwipeSize, SwipeAlpha)

    /** Return from a screen whose content is already released (a closed document) or is video: nothing slides off. */
    fun screenReturn(forward: Int, reduced: Boolean): ContentTransform {
        if (reduced) return EnterTransition.None togetherWith ExitTransition.None
        return fadeIn(smooth()) + slideInHorizontally(ScreenOffset) { -forward * it / 6 } togetherWith fadeOut(fastEffects())
    }

    private fun pop(
        forward: Int,
        offset: FiniteAnimationSpec<IntOffset>,
        size: FiniteAnimationSpec<IntSize>,
        alpha: FiniteAnimationSpec<Float>,
    ): ContentTransform =
        slideInHorizontally(offset) { -forward * it * 3 / 10 } +
            expandHorizontally(size, expandFrom = keptEdge(forward)) +
            fadeIn(alpha, initialAlpha = 0.6f) togetherWith
            slideOutHorizontally(offset) { forward * it }

    // AnimatedContent and the size transitions resolve alignments left to right, whatever the layout direction.
    private fun keptEdge(forward: Int): Alignment.Horizontal = if (forward > 0) Alignment.Start else Alignment.End

    // One-pixel thresholds: the transition ends as soon as it looks finished, and the screen becomes active.
    private val ScreenOffset = spring(Spring.DampingRatioNoBouncy, 420f, IntOffset.VisibilityThreshold)
    private val ScreenSize = spring(Spring.DampingRatioNoBouncy, 420f, IntSize.VisibilityThreshold)
    private val SwipeOffset = tween<IntOffset>(300, easing = LinearEasing)
    private val SwipeSize = tween<IntSize>(300, easing = LinearEasing)
    private val SwipeAlpha = tween<Float>(300, easing = LinearEasing)

    /** The caller supplies logical direction so push and pop mirror in right-to-left layouts. */
    fun horizontal(
        direction: Int,
        distancePx: Int,
        reduced: Boolean,
    ): ContentTransform {
        if (reduced) return EnterTransition.None togetherWith ExitTransition.None
        val enter = fadeIn(defaultEffects()) + slideInHorizontally(defaultSpatial()) {
            direction * (it / 10).coerceAtMost(distancePx)
        }
        val exit = fadeOut(fastEffects()) + slideOutHorizontally(defaultSpatial()) {
            -direction * (it / 14).coerceAtMost(distancePx / 2)
        }
        return enter togetherWith exit
    }
}
