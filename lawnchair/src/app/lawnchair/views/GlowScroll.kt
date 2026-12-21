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
import androidx.recyclerview.widget.RecyclerView

/**
 * iOS-like scrolling for Glow's lists: a flick glides further before it stops (UIScrollView
 * decelerates more gently than Android's default fling) and the ends give way with an
 * elastic stretch instead of a hard stop.
 */
object GlowScroll {

    /** How much further a flick carries than the stock fling. */
    private const val FLING_BOOST = 1.35f

    @JvmStatic
    fun apply(list: RecyclerView) {
        list.overScrollMode = View.OVER_SCROLL_ALWAYS
        if (!GlowGlass.animationsEnabled()) return
        list.onFlingListener = object : RecyclerView.OnFlingListener() {
            private var inner = false

            override fun onFling(velocityX: Int, velocityY: Int): Boolean {
                if (inner) return false
                inner = true
                try {
                    list.fling((velocityX * FLING_BOOST).toInt(), (velocityY * FLING_BOOST).toInt())
                } finally {
                    inner = false
                }
                return true
            }
        }
    }
}
