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

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.launcher3.BubbleTextView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.shortcuts.DeepShortcutView
import java.util.WeakHashMap

/**
 * The app long-press menu in the Glow (iOS 26) style, matched against a screen recording
 * of iOS 26:
 *
 * - one light frosted card (white frost over the blurred home screen) with large corners,
 *   no arrow pointing at the icon, opening below the icon when there is room,
 * - rows with the glyph on the left and the label after it, no hairlines; a little air
 *   between groups (app shortcuts / system actions),
 * - destructive actions (Remove, Uninstall) in red,
 * - the menu springs out of the pressed icon and shrinks back into it,
 * - behind it the home screen and the wallpaper blur and dim, the pressed icon stays sharp.
 */
object GlowPopupStyle {

    private const val WIDTH_DP = 250
    private const val ROW_DP = 44
    const val RADIUS_DP = 26f

    /** Black over the menu's blur: the same as the backdrop dim (GlowFolderBackdrop.DIM_ALPHA). */
    private const val MENU_DIM_ALPHA = 90

    /** White frost over that: a touch lighter than the backdrop, not a bright card. */
    private const val MENU_FROST_ALPHA = 40
    private const val SIDE_DP = 20
    private const val GLYPH_DP = 20
    private const val SHORTCUT_ICON_DP = 22
    private const val OPEN_SCALE_MS = 340L
    private const val OPEN_ALPHA_MS = 90L
    private const val CLOSE_MS = GlowGlass.Motion.MENU_CLOSE_MS
    private const val GLYPH_GAP_DP = 14

    /** The long-pressed icon lifts to this size, on a soft spring with a small bounce. */
    private const val LIFT_SCALE = 1.06f
    private const val LIFT_STIFFNESS = 700f
    private const val LIFT_DAMPING = 0.55f
    private const val GROUP_GAP_DP = 8

    private const val DESTRUCTIVE = 0xFFFF5A52.toInt()

    private val DESTRUCTIVE_CLASSES = setOf("RemoveApp", "UnInstall", "UninstallApp")

    /** Sharp copies of pressed icons, per open menu. */
    private val iconCopies = WeakHashMap<View, View>()

    /** Menus that currently hold the backdrop. */
    private val holders = WeakHashMap<View, Boolean>()

    @JvmStatic
    fun isEnabled(popup: View): Boolean =
        runCatching { Launcher.getLauncher(popup.context) != null }.getOrDefault(false)

    private fun dp(view: View, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, view.resources.displayMetrics).toInt()

    private fun dp(view: View, value: Int): Int = dp(view, value.toFloat())

    // -----------------------------------------------------------------------------------
    // Look
    // -----------------------------------------------------------------------------------

    /**
     * The menu card: white frost over the blurred backdrop (iOS 26 menus are light glass,
     * brighter than what is behind them). Without window blur the frost would show crisp
     * icons through it, so it falls back to Glow's opaque dark glass.
     */
    @JvmStatic
    fun menuGlass(context: android.content.Context, canBlur: Boolean): GlowGlassDrawable {
        val radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, RADIUS_DP, context.resources.displayMetrics)
        return if (canBlur) {
            // The blur shows the wallpaper without the backdrop's dim: dim it the same way
            // first, or the menu glows far brighter than everything around it
            GlowGlassDrawable(context, radius, GlowGlass.Level.CARD, false, MENU_FROST_ALPHA, MENU_DIM_ALPHA)
        } else {
            GlowGlassDrawable(context, radius, GlowGlass.Level.CARD, true, 238)
        }
    }

    /** Restyles the menu and its rows. Safe to call again after rows were added. */
    @JvmStatic
    fun restyle(popup: LinearLayout) {
        if (popup.getTag(R.id.glow_popup_styled) == null) {
            popup.setTag(R.id.glow_popup_styled, true)
            val canBlur = GlowBlur.isAvailable(popup)
            popup.background = menuGlass(popup.context, canBlur).also { if (canBlur) it.bindBlur(popup, 30) }
            popup.clipToOutline = true
            popup.elevation = 0f
            popup.dividerDrawable = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setSize(1, dp(popup, GROUP_GAP_DP))
            }
            popup.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            popup.setOnHierarchyChangeListener(RestyleOnChange(popup))
        }
        for (i in 0 until popup.childCount) {
            val group = popup.getChildAt(i)
            (group.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.topMargin = 0
                it.bottomMargin = 0
            }
            styleGroup(popup, group)
        }
        popup.requestLayout()
    }

    private class RestyleOnChange(private val popup: LinearLayout) : ViewGroup.OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View?, child: View?) {
            popup.post { restyle(popup) }
        }

        override fun onChildViewRemoved(parent: View?, child: View?) = Unit
    }

    private fun styleGroup(popup: LinearLayout, group: View) {
        group.background = null
        group.elevation = 0f
        if (group is DeepShortcutView) {
            styleRow(group)
            return
        }
        if (group !is LinearLayout) return
        if (group.getTag(R.id.glow_popup_styled) == null) {
            group.setTag(R.id.glow_popup_styled, true)
            group.setOnHierarchyChangeListener(RestyleOnChange(popup))
        }
        if (group.orientation == LinearLayout.VERTICAL) {
            group.showDividers = LinearLayout.SHOW_DIVIDER_NONE
            group.setPadding(0, dp(group, 4), 0, dp(group, 4))
        }
        for (i in 0 until group.childCount) {
            when (val child = group.getChildAt(i)) {
                is DeepShortcutView -> styleRow(child)
                is ImageView -> {
                    // Collapsed system actions: a row of glyphs
                    child.background = ripple(unbounded = true)
                    child.imageTintList = ColorStateList.valueOf(tint(child.tag))
                    child.elevation = 0f
                }
                else -> child.elevation = 0f
            }
        }
    }

    private fun styleRow(row: DeepShortcutView) {
        row.background = null
        row.elevation = 0f
        row.minimumHeight = dp(row, ROW_DP)
        row.layoutParams?.let {
            it.width = dp(row, WIDTH_DP)
            if (it.height > 0) it.height = dp(row, ROW_DP)
        }
        val isSystem = row.id == R.id.system_shortcut
        val text: BubbleTextView = row.bubbleText
        val icon: View = row.iconView
        val color = tint(row.tag)
        val iconSize = dp(row, if (isSystem) GLYPH_DP else SHORTCUT_ICON_DP)
        (icon.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width = iconSize
            it.height = iconSize
            it.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            it.marginStart = dp(row, SIDE_DP)
            it.marginEnd = 0
            icon.layoutParams = it
        }
        if (isSystem) icon.backgroundTintList = ColorStateList.valueOf(color)
        text.minHeight = dp(row, ROW_DP)
        text.minimumHeight = dp(row, ROW_DP)
        text.setPaddingRelative(
            dp(row, SIDE_DP) + iconSize + dp(row, GLYPH_GAP_DP),
            text.paddingTop,
            dp(row, SIDE_DP),
            text.paddingBottom,
        )
        text.setTextColor(color)
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.BODY)
        text.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        text.background = ripple(unbounded = false)
    }

    private fun tint(tag: Any?): Int =
        if (tag != null && tag.javaClass.simpleName in DESTRUCTIVE_CLASSES) DESTRUCTIVE else GlowGlass.ON_GLASS

    private fun ripple(unbounded: Boolean) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(46, 255, 255, 255)),
        null,
        if (unbounded) null else ColorDrawable(Color.WHITE),
    )

    // -----------------------------------------------------------------------------------
    // Motion
    // -----------------------------------------------------------------------------------

    /**
     * The menu grows out of the pressed icon with a soft spring, and shrinks back into it.
     * [pivotX] / [pivotY] are the icon's centre and the menu edge next to it, in menu coordinates.
     */
    @JvmStatic
    fun openCloseAnimator(popup: View, isOpening: Boolean, pivotX: Float, pivotY: Float): AnimatorSet {
        popup.pivotX = pivotX
        popup.pivotY = pivotY
        val set = AnimatorSet()
        if (!GlowGlass.animationsEnabled()) {
            popup.alpha = if (isOpening) 1f else 0f
            popup.scaleX = 1f
            popup.scaleY = 1f
            set.duration = 0
            return set
        }
        val from = if (isOpening) 0.35f else 1f
        val to = if (isOpening) 1f else 0.35f
        val scaleX = ObjectAnimator.ofFloat(popup, View.SCALE_X, from, to)
        val scaleY = ObjectAnimator.ofFloat(popup, View.SCALE_Y, from, to)
        val alpha: Animator = ObjectAnimator.ofFloat(popup, View.ALPHA, if (isOpening) 0f else 1f, if (isOpening) 1f else 0f)
        if (isOpening) {
            // iOS 26 (screen recording, 60fps): ~200ms grow with a slight overshoot,
            // content readable after ~90ms.
            // A spring now (GlowGlass.Motion.POP), so it runs a little longer to settle
            val pop = GlowGlass.Motion.POP
            scaleX.duration = OPEN_SCALE_MS
            scaleY.duration = OPEN_SCALE_MS
            scaleX.interpolator = pop
            scaleY.interpolator = pop
            alpha.duration = OPEN_ALPHA_MS
            alpha.interpolator = GlowGlass.Motion.STANDARD
        } else {
            scaleX.duration = CLOSE_MS
            scaleY.duration = CLOSE_MS
            scaleX.interpolator = GlowGlass.Motion.EXIT
            scaleY.interpolator = GlowGlass.Motion.EXIT
            alpha.duration = CLOSE_MS
            alpha.interpolator = GlowGlass.Motion.EXIT
        }
        set.playTogether(scaleX, scaleY, alpha)
        return set
    }

    // -----------------------------------------------------------------------------------
    // Backdrop
    // -----------------------------------------------------------------------------------

    /**
     * Blurs and dims the home screen behind the menu. The pressed icon is shown sharp on top
     * of the blur. Only for icons on the home screen or the dock: in an open folder the
     * folder already holds the backdrop, and the folder itself sits above it.
     */
    @JvmStatic
    fun showBackdrop(popup: View, icon: BubbleTextView) {
        val launcher = runCatching { Launcher.getLauncher(popup.context) }.getOrNull() ?: return
        if (!GlowFolderBackdrop.show(launcher, popup)) return
        holders[popup] = true
        if (!isOnHomeScreen(launcher, icon)) return
        val drawable = icon.icon?.constantState?.newDrawable(icon.resources) ?: return
        val dragLayer = launcher.dragLayer ?: return
        val bounds = Rect()
        icon.getIconBounds(bounds)
        val rect = Rect()
        val scale = dragLayer.getDescendantRectRelativeToSelf(icon, rect)
        val size = (bounds.width() * scale).toInt()
        if (size <= 0) return
        val copy = ImageView(launcher).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.FIT_XY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val lp = com.android.launcher3.views.BaseDragLayer.LayoutParams(size, size).apply {
            ignoreInsets = true
            gravity = Gravity.TOP or Gravity.START
        }
        copy.translationX = rect.left + bounds.left * scale
        copy.translationY = rect.top + bounds.top * scale
        // The finger is still down: the icon sits sunk by the press spring. The sharp copy
        // starts at that size and the icon underneath snaps back where nobody sees it, so
        // nothing jumps when the menu takes over (the copy used to appear at full size over
        // a sunk icon, a visible pop on every long press)
        val pressedScale = GlowIconPress.currentScale(icon)
        GlowIconPress.cancel(icon)
        copy.scaleX = pressedScale
        copy.scaleY = pressedScale
        dragLayer.addView(copy, GlowFolderBackdrop.indexAboveScrim(launcher).coerceIn(0, dragLayer.childCount), lp)
        iconCopies[popup] = copy
        // The pressed icon lifts a little while the menu comes out of it, on a real spring
        // that carries on from the press
        if (GlowGlass.animationsEnabled()) {
            GlowIconPress.springViewScale(copy, LIFT_SCALE, LIFT_STIFFNESS, LIFT_DAMPING)
        } else {
            copy.scaleX = 1f
            copy.scaleY = 1f
        }
    }

    /**
     * Lets go of the backdrop. With [dragStarted] the sharp icon copy goes at once (the
     * dragged icon takes over); otherwise it stays until the blur under it has cleared.
     */
    @JvmStatic
    fun hideBackdrop(popup: View, animate: Boolean, dragStarted: Boolean) {
        if (holders.remove(popup) == null) return
        val launcher = runCatching { Launcher.getLauncher(popup.context) }.getOrNull() ?: return
        val copy = iconCopies.remove(popup)
        val removeCopy = Runnable {
            copy?.let { GlowIconPress.cancelViewScale(it) }
            (copy?.parent as? ViewGroup)?.removeView(copy)
        }
        if (dragStarted) {
            removeCopy.run()
        } else if (copy != null && GlowGlass.animationsEnabled()) {
            // Settles back to the icon's size by the time the backdrop has cleared
            GlowIconPress.cancelViewScale(copy)
            copy.animate().cancel()
            copy.animate().scaleX(1f).scaleY(1f)
                .setDuration(GlowGlass.Motion.MENU_CLOSE_MS)
                .setInterpolator(GlowGlass.Motion.EXIT)
                .start()
        }
        GlowFolderBackdrop.hide(launcher, popup, animate, if (dragStarted) null else removeCopy)
    }

    private fun isOnHomeScreen(launcher: Launcher, view: View): Boolean {
        var v: View? = view
        while (v != null) {
            if (v === launcher.workspace || v === launcher.hotseat) return true
            if (v is com.android.launcher3.folder.Folder) return false
            v = v.parent as? View
        }
        return false
    }
}
