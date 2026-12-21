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

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Blurred wallpaper that travels with a panel drawn by hand (the App Library painted on the
 * scrim). The window's depth blur only reaches full strength near the end of the open
 * animation, so on a phone the library slid in over a sharp wallpaper that went frosty a
 * moment later. This blur is a region of the panel itself: it is at full strength on the
 * first frame and moves with the panel, frame by frame, on the render thread.
 *
 * [host] is any view in the launcher window that redraws the panel (the scrim).
 */
class GlowPanelBlur @JvmOverloads constructor(private val host: View, blurRadiusDp: Int = BLUR_RADIUS_DP) : Drawable.Callback {

    private val density = host.resources.displayMetrics.density
    private val radiusPx = (blurRadiusDp * density).roundToInt()
    private val featherPx = FEATHER_DP * density
    private var body: Drawable? = null
    private val steps = arrayOfNulls<Drawable>(FEATHER_STEPS)
    private var tried = false
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaderKey = 0L
    private val shaderMatrix = android.graphics.Matrix()

    /**
     * Draws the blur in [left]..[bottom] (host coordinates) at [alpha] 0..1, with a soft
     * edge on the side the panel slides in from ([featherOnLeft]): a blur region can't
     * have a gradient, so the edge is a row of thin strips that get more opaque inwards.
     */
    fun draw(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, alpha: Float,
        featherOnLeft: Boolean,
    ) {
        if (alpha <= 0f || !obtain()) return
        val a = alpha.coerceIn(0f, 1f)
        val t = top.roundToInt()
        val b = bottom.roundToInt()
        body?.let {
            it.setBounds(left.roundToInt(), t, right.roundToInt(), b)
            it.alpha = (255 * a).roundToInt()
            it.draw(canvas)
        }
        val w = featherPx / FEATHER_STEPS
        for (i in 0 until FEATHER_STEPS) {
            val d = steps[i] ?: continue
            // Strip 0 touches the panel and is the most opaque
            val inner = if (featherOnLeft) left - i * w else right + i * w
            val outer = if (featherOnLeft) inner - w else inner + w
            // Off screen (the library is fully open): no region at all
            if (max(inner, outer) <= 0f || min(inner, outer) >= host.width) continue
            d.setBounds(min(inner, outer).roundToInt(), t, max(inner, outer).roundToInt(), b)
            d.alpha = (255 * a * (FEATHER_STEPS - i) / (FEATHER_STEPS + 1f)).roundToInt()
            d.draw(canvas)
        }
    }

    /** Drops the blur, for example when the system turns blur off or the window goes away. */
    fun reset() {
        body?.callback = null
        body = null
        for (i in steps.indices) {
            steps[i]?.callback = null
            steps[i] = null
        }
        tried = false
        host.invalidate()
    }

    /**
     * The panel's tint [color] over left..bottom, fading out over a soft edge outside the
     * side it slides in from, so the moving edge is a gradient instead of a hard line.
     */
    fun drawTint(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int,
        featherOnLeft: Boolean,
    ) {
        if (Color.alpha(color) == 0) return
        val l = if (featherOnLeft) left - featherPx else left
        val r = if (featherOnLeft) right else right + featherPx
        val edge = if (featherOnLeft) left else right
        // The gradient is built once per colour and side and moved with the edge, instead
        // of a new shader on every frame of the slide
        val key = (color.toLong() and 0xffffffffL) xor (if (featherOnLeft) 1L shl 63 else 0L)
        if (key != shaderKey || tint.shader == null) {
            shaderKey = key
            val clear = color and 0x00ffffff
            tint.shader = if (featherOnLeft) {
                LinearGradient(-featherPx, 0f, 0f, 0f, clear, color, Shader.TileMode.CLAMP)
            } else {
                LinearGradient(featherPx, 0f, 0f, 0f, clear, color, Shader.TileMode.CLAMP)
            }
        }
        shaderMatrix.setTranslate(edge, 0f)
        tint.shader.setLocalMatrix(shaderMatrix)
        canvas.drawRect(l, top, r, bottom, tint)
    }

    private fun obtain(): Boolean {
        if (!tried && host.isAttachedToWindow) {
            tried = true
            body = GlowBlur.create(host, radiusPx, 0f)?.also { it.callback = this }
            if (body != null) {
                for (i in steps.indices) steps[i] = GlowBlur.create(host, radiusPx, 0f)?.also { it.callback = this }
            }
        }
        return body != null
    }

    override fun invalidateDrawable(who: Drawable) = host.invalidate()

    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        host.postDelayed(what, `when` - android.os.SystemClock.uptimeMillis())
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        host.removeCallbacks(what)
    }

    companion object {
        /** Same as the window's full depth blur (max_depth_blur_radius_enhanced), so the hand-over is invisible. */
        const val BLUR_RADIUS_DP = 30

        /** Width of the soft leading edge of the sliding library. */
        const val FEATHER_DP = 56f
        private const val FEATHER_STEPS = 8
    }
}
