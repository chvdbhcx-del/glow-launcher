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

package app.lawnchair.wallpaper

import android.graphics.Color

/**
 * Liquid Glass adaptive colour: the accent comes from the wallpaper, but not blindly from its
 * "primary" colour, which is often a muddy grey or brown (the biggest area of the picture).
 * Of the wallpaper's three main colours the most vivid one wins, and it is brought into a
 * range that reads as an accent on glass (saturated, mid-light). A grey or black-and-white
 * wallpaper has no colour to give, so Glow keeps its own violet.
 */
object GlowWallpaperAccent {

    /** Glow violet, used when the wallpaper is (almost) colourless. */
    const val FALLBACK = 0xFFB14FE8.toInt()

    /** Below this HSV saturation (weighted by brightness) a colour counts as grey. */
    private const val MIN_CHROMA = 0.16f

    @JvmStatic
    fun pick(primary: Int, secondary: Int?, tertiary: Int?): Int {
        val best = listOfNotNull(primary, secondary, tertiary)
            .maxByOrNull { chroma(it) } ?: return FALLBACK
        if (chroma(best) < MIN_CHROMA) return FALLBACK
        val hsv = FloatArray(3)
        Color.colorToHSV(best, hsv)
        // Saturated enough to read as a colour, bright enough to show on dark glass,
        // not so bright that white text on it disappears
        hsv[1] = hsv[1].coerceIn(0.55f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.72f, 0.92f)
        return Color.HSVToColor(hsv)
    }

    private fun chroma(color: Int): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        // Very dark colours look grey whatever their saturation says
        return hsv[1] * kotlin.math.min(1f, hsv[2] * 1.6f)
    }
}
