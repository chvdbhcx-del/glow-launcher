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

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.views.BaseDragLayer
import java.util.WeakHashMap

/**
 * iOS-style title of an open folder: large bold white name floating above the glass
 * panel (left-aligned with its content) instead of inside it. A tap on it renames the folder (the panel's own name field
 * takes over while typing).
 */
object GlowFolderTitle {

    private const val HEIGHT_DP = 52
    private const val GAP_DP = 18
    private const val TEXT_SP = 28f

    /** iOS 26: the name lines up with the panel's content, not centred. */
    private const val INSET_DP = 22

    private val titles = WeakHashMap<View, TextView>()

    private fun dp(view: View, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), view.resources.displayMetrics).toInt()

    /** Shows the title above [folder]; [onClick] starts renaming. */
    @JvmStatic
    fun show(folder: View, title: CharSequence?, onClick: View.OnClickListener) {
        val launcher = runCatching { Launcher.getLauncher(folder.context) }.getOrNull() ?: return
        val dragLayer = launcher.dragLayer ?: return
        remove(folder)
        val lp = folder.layoutParams as? BaseDragLayer.LayoutParams ?: return
        val height = dp(folder, HEIGHT_DP)
        val view = TextView(launcher).apply {
            text = label(folder, title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SP)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.START or Gravity.BOTTOM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setShadowLayer(dp(folder, 6).toFloat(), 0f, dp(folder, 1).toFloat(), 0x55000000)
            setPaddingRelative(dp(folder, INSET_DP), 0, dp(folder, 8), 0)
            setOnClickListener(onClick)
            contentDescription = text
        }
        val width = if (lp.width > 0) lp.width else folder.width
        val viewLp = BaseDragLayer.LayoutParams(width, height).apply {
            customPosition = true
            x = lp.x
            // Never under the status bar or the camera cutout.
            y = (lp.y - height - dp(folder, GAP_DP)).coerceAtLeast(dragLayer.insets.top)
            this.width = width
            this.height = height
        }
        val index = dragLayer.indexOfChild(folder).let { if (it < 0) dragLayer.childCount else it + 1 }
        dragLayer.addView(view, index.coerceIn(0, dragLayer.childCount), viewLp)
        titles[folder] = view
        if (GlowGlass.animationsEnabled()) {
            view.alpha = 0f
            view.translationY = dp(folder, 10).toFloat()
            view.pivotX = if (folder.layoutDirection == View.LAYOUT_DIRECTION_RTL) width.toFloat() else 0f
            view.pivotY = height.toFloat()
            view.scaleX = 0.92f
            view.scaleY = 0.92f
            view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(GlowGlass.Motion.FOLDER_MS)
                .setInterpolator(GlowGlass.Motion.ENTER)
                .start()
        }
    }

    /** New name after a rename. */
    @JvmStatic
    fun update(folder: View, title: CharSequence?) {
        titles[folder]?.let {
            it.text = label(folder, title)
            it.contentDescription = it.text
        }
    }

    /** While the panel's name field is being edited the floating title steps aside. */
    @JvmStatic
    fun setEditing(folder: View, editing: Boolean) {
        val view = titles[folder] ?: return
        view.animate().cancel()
        view.animate().alpha(if (editing) 0f else 1f)
            .setDuration(GlowGlass.Motion.SHORT)
            .setInterpolator(GlowGlass.Motion.STANDARD)
            .start()
    }

    @JvmStatic
    fun hide(folder: View, animate: Boolean) {
        val view = titles.remove(folder) ?: return
        view.animate().cancel()
        if (animate && GlowGlass.animationsEnabled()) {
            view.animate().alpha(0f).translationY(dp(folder, 8).toFloat()).scaleX(0.94f).scaleY(0.94f)
                .setStartDelay(0)
                .setDuration(GlowGlass.Motion.FOLDER_MS)
                .setInterpolator(GlowGlass.Motion.EXIT)
                .withEndAction { (view.parent as? ViewGroup)?.removeView(view) }
                .start()
        } else {
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    /** True when [ev] lands on the folder's floating title (a tap there renames, not closes). */
    @JvmStatic
    fun isOverTitle(folder: View, dragLayer: BaseDragLayer<*>, ev: android.view.MotionEvent): Boolean {
        val view = titles[folder] ?: return false
        return view.alpha > 0.5f && dragLayer.isEventOverView(view, ev)
    }

    private fun remove(folder: View) {
        titles.remove(folder)?.let { (it.parent as? ViewGroup)?.removeView(it) }
    }

    private fun label(folder: View, title: CharSequence?): CharSequence =
        if (title.isNullOrBlank()) folder.context.getString(R.string.glow_folder_untitled) else title
}
