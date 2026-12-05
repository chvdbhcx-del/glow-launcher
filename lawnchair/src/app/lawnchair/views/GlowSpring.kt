/*
 * Copyright 2026 Glow Launcher contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.views

import android.animation.ValueAnimator
import android.content.Context
import com.android.launcher3.anim.SpringAnimationBuilder
import kotlin.math.abs

/**
 * iOS-like finish of a gesture: after the finger lets go, the motion carries on with the
 * finger's speed and settles on a spring, instead of restarting on a fixed curve (which
 * felt like the screen stopped and was then pushed again).
 */
object GlowSpring {

    /** Spring response of about 0.38 s, like UIKit's default interactive spring. */
    private const val STIFFNESS = 270f

    /** Slightly under-damped: a soft landing without a visible bounce. */
    private const val DAMPING = 0.92f

    private const val MIN_DURATION_MS = 160L

    /**
     * Plays [player] (a fraction animator, as in AnimatorPlaybackController) from [from] to
     * [to], starting at [velocity] (fraction per second along the value axis: positive
     * means the value grows). The animator is started; its listeners run as usual.
     */
    @JvmStatic
    fun play(context: Context, player: ValueAnimator, from: Float, to: Float, velocity: Float) {
        val span = to - from
        player.setFloatValues(from, to)
        if (abs(span) < 0.001f) {
            player.duration = 0
            player.start()
            return
        }
        val spring = SpringAnimationBuilder(context)
            .setStartValue(from)
            .setEndValue(to)
            .setStartVelocity(velocity)
            .setStiffness(STIFFNESS)
            .setDampingRatio(DAMPING)
            .setMinimumVisibleChange(1f / 1000f)
            .computeParams()
        val springMs = spring.duration.coerceAtLeast(1L)
        val duration = springMs.coerceAtLeast(MIN_DURATION_MS)
        player.duration = duration
        // The spring's position mapped onto from..to; never past the end state (launcher
        // states can't go beyond 0..1)
        player.setInterpolator { t ->
            if (t >= 1f) {
                1f
            } else {
                val springFraction = (t * duration / springMs).coerceAtMost(1f)
                ((spring.getInterpolatedValue(springFraction) - from) / span).coerceIn(-0.05f, 1f)
            }
        }
        player.start()
    }

}
