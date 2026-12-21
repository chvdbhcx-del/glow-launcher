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
import app.lawnchair.LawnchairLauncher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut

/** "Edit Home Screen" in an icon's long-press menu, as on iOS: starts the jiggle mode. */
class GlowEditHomeShortcut(
    private val launcher: LawnchairLauncher,
    itemInfo: ItemInfo,
    originalView: View,
) : SystemShortcut<LawnchairLauncher>(
    R.drawable.ic_glow_edit_home,
    R.string.glow_edit_home_screen,
    launcher,
    itemInfo,
    originalView,
) {
    override fun onClick(v: View) {
        dismissTaskMenuView()
        launcher.stateManager.goToState(LauncherState.EDIT_MODE)
    }

    companion object {
        @JvmField
        val FACTORY = SystemShortcut.Factory { activity: LawnchairLauncher, itemInfo: ItemInfo, view: View ->
            if (itemInfo.container == CONTAINER_DESKTOP || itemInfo.container == CONTAINER_HOTSEAT) {
                GlowEditHomeShortcut(activity, itemInfo, view)
            } else {
                null
            }
        }
    }
}
