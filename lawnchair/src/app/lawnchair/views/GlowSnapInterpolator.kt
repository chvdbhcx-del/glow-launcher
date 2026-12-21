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

import android.view.animation.Interpolator
import kotlin.math.abs
import kotlin.math.exp

/**
 * The curve a scroller (OverScroller) follows when a page settles after the finger lets go.
 *
 * iOS pages don't restart on a fixed curve when you let go: the page keeps the finger's
 * speed and a critically damped spring brings it to rest. [prepare] arms that spring with
 * the release velocity and returns how long it takes to settle; until then (and after
 * [useDefault]) the scroller keeps its stock curve for programmatic page changes.
 */
class GlowSnapInterpolator(private val fallback: Interpolator) : Interpolator {

    private var spring = false
    private var v0 = 0f
    private var durationS = 0f

    /**
     * Arms the spring for a settle that starts at [velocity], in units of the whole
     * distance per second (positive towards the target). Returns the duration in ms.
     */
    fun prepare(velocity: Float): Int {
        // Critically damped: never past the page. A faster start than ω would overshoot.
        v0 = velocity.coerceIn(-OMEGA, OMEGA)
        var t = 0f
        while (t < MAX_S) {
            t += STEP_S
            if (abs(displacement(t)) < REST_DISTANCE && abs(speed(t)) < REST_SPEED) break
        }
        durationS = t.coerceIn(MIN_S, MAX_S)
        spring = true
        return (durationS * 1000f).toInt()
    }

    /** Back to the stock curve (for snaps that don't come from a release). */
    fun useDefault() {
        spring = false
    }

    override fun getInterpolation(input: Float): Float {
        if (!spring) return fallback.getInterpolation(input)
        if (input >= 1f) return 1f
        return 1f + displacement(input * durationS)
    }

    // y(t) = x(t) - 1, y(0) = -1, y'(0) = v0
    private fun displacement(t: Float): Float = (-1f + (v0 - OMEGA) * t) * exp(-OMEGA * t)

    private fun speed(t: Float): Float =
        ((v0 - OMEGA) - OMEGA * (-1f + (v0 - OMEGA) * t)) * exp(-OMEGA * t)

    companion object {
        /** Spring response ~0.42 s (2π / ω), like a UIScrollView page settling. */
        private const val OMEGA = 15f
        private const val STEP_S = 1f / 240f
        private const val REST_DISTANCE = 0.0015f
        private const val REST_SPEED = 0.03f
        private const val MIN_S = 0.12f
        private const val MAX_S = 0.9f
    }
}
