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
import android.graphics.drawable.Drawable
import android.view.View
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

    private val radiusPx = (blurRadiusDp * host.resources.displayMetrics.density).roundToInt()
    private var blur: Drawable? = null
    private var tried = false

    /** Draws the blur in [left]..[bottom] (host coordinates) at [alpha] 0..1. */
    fun draw(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, alpha: Float) {
        if (alpha <= 0f) return
        val b = obtain() ?: return
        b.setBounds(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())
        b.alpha = (255 * alpha.coerceIn(0f, 1f)).roundToInt()
        b.draw(canvas)
    }

    /** Drops the blur, for example when the system turns blur off or the window goes away. */
    fun reset() {
        blur?.callback = null
        blur = null
        tried = false
        host.invalidate()
    }

    private fun obtain(): Drawable? {
        if (!tried && host.isAttachedToWindow) {
            tried = true
            blur = GlowBlur.create(host, radiusPx, 0f)?.also { it.callback = this }
        }
        return blur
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
    }
}
