package com.xdutsuay.chidori.theme

import android.provider.Settings
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Shared motion tokens for the app's Compose surfaces. Reuse these instead of
 * hard-coding durations/easings so transitions stay consistent. Honors the
 * system animator duration scale (`Settings.Global.ANIMATOR_DURATION_SCALE`):
 * when animations are removed (scale == 0) [animationsEnabled] is false and
 * callers should skip non-essential motion.
 */
object Motion {
    const val FAST_MS = 120
    const val MEDIUM_MS = 220
    const val SLOW_MS = 360

    /** Default system animator duration scale (1x). */
    const val DEFAULT_ANIMATOR_DURATION_SCALE = 1f

    val standardEasing: Easing = FastOutSlowInEasing
    val emphasizedEasing: Easing = FastOutSlowInEasing
    val decelerateEasing: Easing = LinearOutSlowInEasing

    fun animationsEnabled(durationScale: Float): Boolean =
        durationScale.isFinite() && durationScale > 0f

    /** Tween spec helpers that already respect a reduced-motion flag. */
    fun <T> fastSpec(reducedMotion: Boolean): androidx.compose.animation.core.AnimationSpec<T> =
        if (reducedMotion) androidx.compose.animation.core.snap() else tween(FAST_MS, easing = standardEasing)

    fun <T> mediumSpec(reducedMotion: Boolean): androidx.compose.animation.core.AnimationSpec<T> =
        if (reducedMotion) androidx.compose.animation.core.snap() else tween(MEDIUM_MS, easing = standardEasing)

    fun <T> slowSpec(reducedMotion: Boolean): androidx.compose.animation.core.AnimationSpec<T> =
        if (reducedMotion) androidx.compose.animation.core.snap() else tween(SLOW_MS, easing = emphasizedEasing)
}

/** Reads the system animator duration scale once per composition of the caller. */
@Composable
fun rememberMotionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) {
        val scale = Settings.Global.getFloat(
            resolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            Motion.DEFAULT_ANIMATOR_DURATION_SCALE,
        )
        Motion.animationsEnabled(scale)
    }
}