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

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * iOS "continuous" corners: the curve eases into the straight edge instead of a circular
 * arc meeting it abruptly (Figma's corner smoothing; 0.6 is what Apple's shapes match).
 */
object GlowSquircle {

    const val IOS_SMOOTHING = 0.6f

    /** Replaces [out] with a rounded rect of [rect] with smoothed corners of [radius]. */
    @JvmStatic
    @JvmOverloads
    fun path(out: Path, rect: RectF, radius: Float, smoothing: Float = IOS_SMOOTHING): Path {
        out.reset()
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) return out
        val budget = min(w, h) / 2f
        val r = min(radius, budget)
        if (r <= 0.5f) {
            out.addRect(rect, Path.Direction.CW)
            return out
        }
        // Corner geometry (figma-squircle, preserveSmoothing = false)
        val s = min(smoothing, budget / r - 1f).coerceAtLeast(0f)
        val p = min((1f + s) * r, budget)
        val arcMeasure = 90f * (1f - s)
        val arcSection = sin(rad(arcMeasure / 2f)) * r * sqrt(2f)
        val alpha = (90f - arcMeasure) / 2f
        val p3p4 = r * tan(rad(alpha / 2f))
        val beta = 45f * s
        val c = p3p4 * cos(rad(beta))
        val d = c * tan(rad(beta))
        val b = (p - arcSection - c - d) / 3f
        val a = 2f * b
        val k = 4f / 3f * tan(rad(arcMeasure / 4f))

        val l = rect.left
        val t = rect.top
        val rt = rect.right
        val bt = rect.bottom
        out.moveTo(l + p, t)
        // Corners clockwise: top-right, bottom-right, bottom-left, top-left.
        // (cornerX, cornerY) is the sharp corner, (ux, uy) the incoming edge direction,
        // (vx, vy) the outgoing one.
        corner(out, rt, t, 1f, 0f, 0f, 1f, p, a, b, c, d, r, k)
        corner(out, rt, bt, 0f, 1f, -1f, 0f, p, a, b, c, d, r, k)
        corner(out, l, bt, -1f, 0f, 0f, -1f, p, a, b, c, d, r, k)
        corner(out, l, t, 0f, -1f, 1f, 0f, p, a, b, c, d, r, k)
        out.close()
        return out
    }

    private fun corner(
        out: Path, cx: Float, cy: Float, ux: Float, uy: Float, vx: Float, vy: Float,
        p: Float, a: Float, b: Float, c: Float, d: Float, r: Float, k: Float,
    ) {
        // Point at distance s back along the incoming edge and t along the outgoing one
        fun x(s: Float, t: Float) = cx - ux * s + vx * t
        fun y(s: Float, t: Float) = cy - uy * s + vy * t
        out.lineTo(x(p, 0f), y(p, 0f))
        val ax = x(p - a - b - c, d)
        val ay = y(p - a - b - c, d)
        out.cubicTo(x(p - a, 0f), y(p - a, 0f), x(p - a - b, 0f), y(p - a - b, 0f), ax, ay)
        val bx = x(d, p - a - b - c)
        val by = y(d, p - a - b - c)
        // The arc between them, on the corner circle (centre r in from both edges)
        val ox = x(r, r)
        val oy = y(r, r)
        val chordX = bx - ax
        val chordY = by - ay
        var tax = -(ay - oy)
        var tay = ax - ox
        if (tax * chordX + tay * chordY < 0f) { tax = -tax; tay = -tay }
        var tbx = -(by - oy)
        var tby = bx - ox
        if (tbx * chordX + tby * chordY < 0f) { tbx = -tbx; tby = -tby }
        // Tangents have length r already (perpendicular to a radius)
        out.cubicTo(ax + tax * k, ay + tay * k, bx - tbx * k, by - tby * k, bx, by)
        out.cubicTo(x(0f, p - a - b), y(0f, p - a - b), x(0f, p - a), y(0f, p - a), x(0f, p), y(0f, p))
    }

    private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()
}
