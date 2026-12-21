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

import android.view.View
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.icons.FastBitmapDrawable
import java.util.WeakHashMap

/**
 * Liquid Glass press feedback for app icons: the icon sinks under the finger on a quick,
 * firm spring and, when the finger lifts, bounces back past its size and settles, like a
 * soft rubber key. Replaces AOSP's feedback (the icon grows by 10% on a fixed curve).
 *
 * The icon drawable is scaled, not the view: the view's own scale belongs to the
 * workspace's reorder bounce.
 */
object GlowIconPress {

    /** How far the icon sinks while held. */
    private const val PRESSED_SCALE = 0.88f

    /** Sinking: quick and without bounce (~90 ms). */
    private const val PRESS_STIFFNESS = 1400f
    private const val PRESS_DAMPING = 1f

    /** Release: a jelly bounce, overshoots ~3% and settles in ~400 ms. */
    private const val RELEASE_STIFFNESS = 520f
    private const val RELEASE_DAMPING = 0.42f

    private val ICON_SCALE = object : FloatPropertyCompat<FastBitmapDrawable>("glowIconScale") {
        override fun getValue(icon: FastBitmapDrawable): Float = FastBitmapDrawable.SCALE.get(icon)
        override fun setValue(icon: FastBitmapDrawable, value: Float) {
            FastBitmapDrawable.SCALE.setValue(icon, value)
        }
    }

    private class Press(val icon: FastBitmapDrawable, val spring: SpringAnimation) {
        var pressed = false
    }

    private val presses = WeakHashMap<View, Press>()

    /** Whether Glow handles the press (springs on, i.e. animations aren't turned off). */
    @JvmStatic
    fun isEnabled(): Boolean = GlowGlass.animationsEnabled()

    /**
     * Removes `state_pressed` from a view's drawable state, so the icon drawable doesn't run
     * its own (AOSP) press animation on top of ours. Later entries move up, as a 0 ends the
     * state list.
     */
    @JvmStatic
    fun withoutPressedState(state: IntArray): IntArray {
        var write = 0
        for (s in state) {
            if (s != android.R.attr.state_pressed) state[write++] = s
        }
        while (write < state.size) state[write++] = 0
        return state
    }

    /** Springs [icon] (the icon [view] shows) to its pressed or normal size. */
    @JvmStatic
    fun setPressed(view: View, icon: FastBitmapDrawable?, pressed: Boolean) {
        if (icon == null) {
            cancel(view)
            return
        }
        var press = presses[view]
        if (press != null && press.icon !== icon) {
            press.spring.cancel()
            press.icon.resetScale()
            press = null
        }
        if (press == null) {
            if (!pressed) return
            press = Press(icon, SpringAnimation(icon, ICON_SCALE).setMinimumVisibleChange(
                SpringAnimation.MIN_VISIBLE_CHANGE_SCALE,
            ))
            presses[view] = press
        }
        if (press.pressed == pressed) return
        press.pressed = pressed
        val force = SpringForce(if (pressed) PRESSED_SCALE else 1f)
            .setStiffness(if (pressed) PRESS_STIFFNESS else RELEASE_STIFFNESS)
            .setDampingRatio(if (pressed) PRESS_DAMPING else RELEASE_DAMPING)
        press.spring.setSpring(force)
        // Keep the current speed: a quick tap turns around mid-sink and bounces up
        press.spring.start()
    }

    /** The icon's drawn scale right now (1 when it isn't pressed). */
    @JvmStatic
    fun currentScale(view: View): Float {
        val press = presses[view] ?: return 1f
        return FastBitmapDrawable.SCALE.get(press.icon)
    }

    private val viewSprings = WeakHashMap<View, Pair<SpringAnimation, SpringAnimation>>()

    /**
     * Springs a whole view's scale to [target], keeping the speed of a spring already
     * running on it. Used for views without an icon drawable (folder icons, icon copies).
     */
    @JvmStatic
    fun springViewScale(view: View, target: Float, stiffness: Float, damping: Float) {
        val springs = viewSprings.getOrPut(view) {
            SpringAnimation(view, androidx.dynamicanimation.animation.DynamicAnimation.SCALE_X)
                .setMinimumVisibleChange(SpringAnimation.MIN_VISIBLE_CHANGE_SCALE) to
                SpringAnimation(view, androidx.dynamicanimation.animation.DynamicAnimation.SCALE_Y)
                    .setMinimumVisibleChange(SpringAnimation.MIN_VISIBLE_CHANGE_SCALE)
        }
        for (spring in listOf(springs.first, springs.second)) {
            spring.setSpring(SpringForce(target).setStiffness(stiffness).setDampingRatio(damping))
            spring.start()
        }
    }

    /** Stops a [springViewScale] where it is. */
    @JvmStatic
    fun cancelViewScale(view: View) {
        viewSprings.remove(view)?.let {
            it.first.cancel()
            it.second.cancel()
        }
    }

    /**
     * Press feedback for a whole view (folder icons): the same sink and bounce as app
     * icons. [pivotX] / [pivotY] are the centre of what is drawn as the icon.
     */
    @JvmStatic
    fun setViewPressed(view: View, pressed: Boolean, pivotX: Float, pivotY: Float) {
        if (!isEnabled()) return
        val current = viewSprings[view]
        if (!pressed && current == null && view.scaleX == 1f) return
        view.pivotX = pivotX
        view.pivotY = pivotY
        if (pressed) {
            springViewScale(view, PRESSED_SCALE, PRESS_STIFFNESS, PRESS_DAMPING)
        } else {
            springViewScale(view, 1f, RELEASE_STIFFNESS, RELEASE_DAMPING)
        }
    }

    /** Snaps the icon back to its size (drag starts, icon recycled). */
    @JvmStatic
    fun cancel(view: View) {
        val press = presses.remove(view) ?: return
        press.spring.cancel()
        press.icon.resetScale()
    }
}
