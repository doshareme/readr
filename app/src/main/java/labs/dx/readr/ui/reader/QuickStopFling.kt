package labs.dx.readr.ui.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import kotlin.math.sign

/**
 * Fling for reading: a flick sets off quickly, then friction takes over hard, so the page slows
 * down fast and eases to a stop instead of coasting several screens past where you meant.
 */
@Composable
internal fun rememberQuickStopFling(): FlingBehavior {
    val density = LocalDensity.current.density
    return remember(density) {
        QuickStopFling(
            decay = exponentialDecay(frictionMultiplier = 1.45f, absVelocityThreshold = 0.5f),
            maxVelocity = 9_000f * density / 2.75f
        )
    }
}

private class QuickStopFling(
    private val decay: DecayAnimationSpec<Float>,
    private val maxVelocity: Float,
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) < 1f) return initialVelocity
        // A little extra launch speed keeps short flicks lively; the cap stops runaway jumps.
        val velocity = (initialVelocity * 1.15f).let { sign(it) * minOf(abs(it), maxVelocity) }
        var remaining = velocity
        var previous = 0f
        AnimationState(initialValue = 0f, initialVelocity = velocity).animateDecay(decay) {
            val delta = value - previous
            val consumed = scrollBy(delta)
            previous = value
            remaining = this.velocity
            // Hit the start or end of the document: stop rather than pushing against it.
            if (abs(delta - consumed) > 0.5f) cancelAnimation()
        }
        return remaining
    }
}
