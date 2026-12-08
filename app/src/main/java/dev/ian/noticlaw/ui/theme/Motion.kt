package dev.ian.noticlaw.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Material Design 3 Expressive motion physics tokens for NotiClaw.
 *
 * Follows MD3's dual-track spring model:
 * - Spatial springs drive position, bounds, and scale with subtle expressive elasticity.
 * - Effects springs drive opacity and color with zero overshoot (critically damped).
 */
object NotiClawMotion {

    fun <T> spatialFast(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = 750f
    )

    fun <T> spatialDefault(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.84f,
        stiffness = 420f
    )

    fun <T> spatialExpressive(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.72f,
        stiffness = 380f
    )

    fun <T> effectsFast(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 1400f
    )

    fun <T> effectsDefault(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 700f
    )

    fun <T> effectsSlow(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 380f
    )

    fun sharedAxisXEnter(forward: Boolean): EnterTransition {
        val offsetFraction = if (forward) 1 else -1
        return slideInHorizontally(
            animationSpec = spatialDefault<IntOffset>(),
            initialOffsetX = { fullWidth -> offsetFraction * (fullWidth / 7) }
        ) + fadeIn(animationSpec = effectsDefault())
    }

    fun sharedAxisXExit(forward: Boolean): ExitTransition {
        val offsetFraction = if (forward) -1 else 1
        return slideOutHorizontally(
            animationSpec = spatialDefault<IntOffset>(),
            targetOffsetX = { fullWidth -> offsetFraction * (fullWidth / 10) }
        ) + fadeOut(animationSpec = effectsFast())
    }

    fun sharedAxisXTransform(forward: Boolean): ContentTransform =
        sharedAxisXEnter(forward) togetherWith sharedAxisXExit(forward)

    fun expandSectionEnter(): EnterTransition =
        expandVertically(
            animationSpec = spatialDefault<IntSize>(),
            expandFrom = Alignment.Top
        ) + fadeIn(animationSpec = effectsDefault())

    fun collapseSectionExit(): ExitTransition =
        shrinkVertically(
            animationSpec = spatialFast<IntSize>(),
            shrinkTowards = Alignment.Top
        ) + fadeOut(animationSpec = effectsFast())

    fun counterRollTransform(increasing: Boolean): ContentTransform {
        val sign = if (increasing) 1 else -1
        return (
            slideInVertically(
                animationSpec = spatialFast<IntOffset>(),
                initialOffsetY = { height -> sign * (height / 2) }
            ) + fadeIn(animationSpec = effectsFast())
            ) togetherWith (
            slideOutVertically(
                animationSpec = spatialFast<IntOffset>(),
                targetOffsetY = { height -> -sign * (height / 2) }
            ) + fadeOut(animationSpec = effectsFast())
            )
    }

    fun badgePopTransform(): ContentTransform =
        (
            scaleIn(
                animationSpec = spatialExpressive(),
                initialScale = 0.72f
            ) + fadeIn(animationSpec = effectsFast())
            ) togetherWith (
            scaleOut(
                animationSpec = spatialFast(),
                targetScale = 0.85f
            ) + fadeOut(animationSpec = effectsFast())
            )
}
