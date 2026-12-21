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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import com.android.launcher3.InsettableFrameLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import java.lang.ref.WeakReference

/**
 * iOS-style backdrop behind an opened home screen folder or an app's long-press menu:
 * the wallpaper, the home screen and the dock are blurred (Android 12+) and dimmed.
 *
 * The dim is one full-screen layer in the drag layer, right above the workspace and the
 * dock and below the folder or menu. It used to be a foreground on the workspace and on
 * the dock, but a view draws its foreground inside its padding: the dim stopped short of
 * the screen edges (a lighter frame around the screen) and was doubled where the dock
 * overlaps the workspace (a band across the dock).
 *
 * Several surfaces can hold the backdrop at once (a menu opened inside an open folder);
 * it stays until the last one lets go.
 */
object GlowFolderBackdrop {

    // Measured on the iOS 26 recording: folder ~220ms, long-press menu ~150ms
    private const val OPEN_MS = GlowGlass.Motion.FOLDER_MS
    private const val CLOSE_MS = GlowGlass.Motion.FOLDER_MS
    private const val MENU_OPEN_MS = 150L
    private const val MENU_CLOSE_MS = GlowGlass.Motion.MENU_CLOSE_MS
    private const val BLUR_DP = 22f
    private const val WALLPAPER_BLUR_DP = 40

    /** The blur radius is updated once it moved by this much (px): smooth, not stepped. */
    private const val BLUR_MIN_CHANGE_PX = 0.75f
    private const val DIM_ALPHA = 90
    private const val DIM_ALPHA_NO_BLUR = 140

    /** Owner used by folders (they call the one-argument forms). */
    private val FOLDER = Any()

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var launcherRef: WeakReference<Launcher>? = null
    private var scrimRef: WeakReference<View>? = null
    private var lastBlurRadius = -1f
    private val owners = mutableSetOf<Any>()
    private var onHidden = mutableListOf<() -> Unit>()

    @JvmStatic
    fun show(launcher: Launcher) = show(launcher, FOLDER)

    /** Shows the backdrop for [owner]. Returns false when the launcher is not on the home screen. */
    @JvmStatic
    fun show(launcher: Launcher, owner: Any): Boolean {
        if (!launcher.isInState(LauncherState.NORMAL) && !launcher.isInState(LauncherState.EDIT_MODE)) {
            return false
        }
        if (launcherRef?.get() !== launcher) owners.clear()
        owners.add(owner)
        // Whoever was waiting for the backdrop to clear is not going to see that now
        flushHidden()
        animateTo(launcher, 1f, if (owner === FOLDER) OPEN_MS else MENU_OPEN_MS)
        return true
    }

    @JvmStatic
    fun hide(launcher: Launcher, animate: Boolean) = hide(launcher, FOLDER, animate, null)

    /**
     * Lets go of the backdrop for [owner]; it clears once no owner is left. [done] runs once
     * it is fully gone (or at once when another owner still holds it).
     */
    @JvmStatic
    fun hide(launcher: Launcher, owner: Any, animate: Boolean, done: Runnable?) {
        owners.remove(owner)
        if (owners.isNotEmpty() || (progress == 0f && animator == null)) {
            done?.run()
            return
        }
        done?.let { onHidden.add { it.run() } }
        if (animate && GlowGlass.animationsEnabled()) {
            animateTo(launcher, 0f, if (owner === FOLDER) CLOSE_MS else MENU_CLOSE_MS)
        } else {
            animator?.cancel()
            animator = null
            apply(launcher, 0f)
        }
    }

    /** Clears the state kept for a launcher instance that is going away. */
    @JvmStatic
    fun onLauncherDestroyed(launcher: Launcher) {
        if (launcherRef?.get() !== launcher) return
        animator?.cancel()
        animator = null
        progress = 0f
        lastBlurRadius = -1f
        launcherRef = null
        scrimRef = null
        owners.clear()
        onHidden.clear()
    }

    private fun animateTo(launcher: Launcher, target: Float, duration: Long) {
        animator?.cancel()
        animator = null
        if (launcherRef?.get() !== launcher) {
            // New launcher instance: start from a clean state
            progress = 0f
            lastBlurRadius = -1f
            scrimRef = null
        }
        launcherRef = WeakReference(launcher)
        if (!GlowGlass.animationsEnabled()) {
            apply(launcher, target)
            return
        }
        val ref = WeakReference(launcher)
        animator = ValueAnimator.ofFloat(progress, target).apply {
            this.duration = duration
            // Same curves as the rest of Glow: soft landing on open, steady clear on close
            interpolator = if (target > progress) GlowGlass.Motion.ENTER else GlowGlass.Motion.STANDARD
            addUpdateListener {
                val l = ref.get()
                if (l == null || l.isDestroyed) it.cancel() else apply(l, it.animatedValue as Float)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animator === animation) animator = null
                }
            })
            start()
        }
    }

    private fun targets(launcher: Launcher): List<View> =
        listOfNotNull(launcher.workspace, launcher.hotseat, launcher.workspace?.pageIndicator as? View)

    /** The full-screen dim layer, added right above the workspace, the dock and the page dots. */
    private fun scrim(launcher: Launcher, create: Boolean): View? {
        scrimRef?.get()?.let { if (it.parent === launcher.dragLayer) return it }
        if (!create) return null
        val dragLayer = launcher.dragLayer ?: return null
        val index = targets(launcher).maxOf { dragLayer.indexOfChild(it) } + 1
        val view = View(launcher).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
            background = ScrimDrawable(this)
        }
        // BaseDragLayer.LayoutParams: any other kind is converted by the drag layer and
        // loses ignoreInsets, and the dim then stops below the status bar
        val lp = com.android.launcher3.views.BaseDragLayer.LayoutParams(
            InsettableFrameLayout.LayoutParams.MATCH_PARENT,
            InsettableFrameLayout.LayoutParams.MATCH_PARENT,
        ).apply { ignoreInsets = true }
        dragLayer.addView(view, index.coerceIn(0, dragLayer.childCount), lp)
        scrimRef = WeakReference(view)
        return view
    }

    /** Where surfaces that must stay sharp over the backdrop (the pressed icon) go. */
    @JvmStatic
    fun indexAboveScrim(launcher: Launcher): Int {
        val dragLayer = launcher.dragLayer
        val scrim = scrim(launcher, create = false)
        return if (scrim != null) {
            dragLayer.indexOfChild(scrim) + 1
        } else {
            targets(launcher).maxOf { dragLayer.indexOfChild(it) } + 1
        }
    }

    private fun apply(launcher: Launcher, value: Float) {
        progress = value
        val canBlur = GlowGlass.canAffordBlur(launcher)
        val dim = ((if (canBlur) DIM_ALPHA else DIM_ALPHA_NO_BLUR) * value).toInt()
        // The blur grows with the motion. It used to move in 8 steps, which showed as the
        // home screen going out of focus in visible jerks
        val radius = if (canBlur) BLUR_DP * launcher.resources.displayMetrics.density * value else 0f
        val updateBlur = lastBlurRadius < 0f ||
            kotlin.math.abs(radius - lastBlurRadius) >= BLUR_MIN_CHANGE_PX ||
            (radius < 0.5f) != (lastBlurRadius < 0.5f) || value >= 1f
        if (updateBlur) lastBlurRadius = radius
        if (value <= 0f) {
            scrim(launcher, create = false)?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            scrimRef = null
        } else {
            scrim(launcher, create = true)?.let { view ->
                (view.background as? ScrimDrawable)?.set(dim, value, canBlur)
            }
        }
        targets(launcher).forEach { view ->
            // Older builds dimmed with a foreground: clear any that is left
            if (view.foreground is ColorDrawable) view.foreground = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (updateBlur || value <= 0f)) {
                view.setRenderEffect(
                    if (canBlur && radius >= 0.5f) {
                        RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
                    } else {
                        null
                    },
                )
            }
        }
        if (value <= 0f) flushHidden()
    }

    private fun flushHidden() {
        if (onHidden.isEmpty()) return
        val callbacks = onHidden
        onHidden = mutableListOf()
        callbacks.forEach { it() }
    }

    /** Blurred wallpaper (where the system blurs windows) under a black dim. */
    private class ScrimDrawable(private val host: View) : Drawable() {
        private val paint = Paint().apply { color = Color.BLACK }
        private var blur: Drawable? = null
        private var blurTried = false
        private var blurAlpha = 0

        fun set(dimAlpha: Int, value: Float, canBlur: Boolean) {
            paint.alpha = dimAlpha
            blurAlpha = if (canBlur) (255 * value).toInt().coerceIn(0, 255) else 0
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (blurAlpha > 0 && !blurTried && host.isAttachedToWindow) {
                blurTried = true
                blur = GlowBlur.create(host, (WALLPAPER_BLUR_DP * host.resources.displayMetrics.density).toInt(), 0f)
            }
            blur?.let {
                it.bounds = bounds
                it.alpha = blurAlpha
                if (blurAlpha > 0) it.draw(canvas)
            }
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
