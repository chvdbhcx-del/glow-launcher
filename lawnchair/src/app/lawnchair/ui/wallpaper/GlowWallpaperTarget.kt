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

package app.lawnchair.ui.wallpaper

import android.app.Activity
import android.app.WallpaperManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import app.lawnchair.views.GlowSheet
import com.android.launcher3.R

/** Shared bits of the Wallpapers and Themes screens: where to apply, and a busy dialog. */
internal object GlowWallpaperTarget {

    /** Asks Home screen / Lock screen / Both, then calls [onPick] with the WallpaperManager flags. */
    fun ask(activity: Activity, onPick: (Int) -> Unit) {
        val sheet = GlowSheet(activity).title(activity.getString(R.string.glow_wallpaper_apply))
        listOf(
            R.string.glow_wallpaper_home to WallpaperManager.FLAG_SYSTEM,
            R.string.glow_wallpaper_lock to WallpaperManager.FLAG_LOCK,
            R.string.glow_wallpaper_both to (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK),
        ).forEach { (label, flags) ->
            sheet.choice(activity.getString(label), primary = flags == BOTH) {
                sheet.dismiss()
                onPick(flags)
            }
        }
        sheet.show()
    }

    private const val BOTH = WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK

    /** Page text on the dark Glow background. */
    const val TEXT = 0xFFF5F5F7.toInt()

    /**
     * The same graphite night as Glow settings: dark bars with light icons and one
     * faint light from the top.
     */
    @Suppress("DEPRECATION")
    fun stylePage(activity: Activity, root: View) {
        val base = 0xFF0E0E11.toInt()
        activity.window.statusBarColor = base
        activity.window.navigationBarColor = base
        activity.window.decorView.systemUiVisibility = 0
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.rgb(0x1C, 0x1C, 0x21), base, base),
        )
    }

    /** A small non-cancelable "Applying…" sheet shown while the wallpaper is written. */
    fun showBusy(activity: Activity): GlowSheet =
        GlowSheet(activity).progress(activity.getString(R.string.glow_wallpaper_applying)).show(cancelable = false)
}
