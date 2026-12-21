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
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.Interpolator
import android.widget.Button
import android.widget.TextView
import com.android.launcher3.R
import com.android.launcher3.util.Themes
import app.lawnchair.preferences2.firstCached
import kotlin.math.max

/**
 * Glow design tokens: one place for the frosted "glass" material, pills and the
 * accessibility basics every Glow control shares (button role, 48dp touch area).
 *
 * The glass adapts to the wallpaper: over a light wallpaper (the launcher's
 * `isWorkspaceDarkText` hint) it turns into a dark tint, so white labels keep
 * their contrast instead of fading into a pale background.
 */
object GlowGlass {

    /** Glow violet: the default accent and the fallback when the theme has none. */
    const val ACCENT = 0xFFB14FE8.toInt()

    /** The accent the user picked (Themes or Settings > Colors), falling back to [ACCENT]. */
    @JvmStatic
    fun accent(context: Context): Int = runCatching {
        val prefs = app.lawnchair.preferences2.PreferenceManager2.getInstance(context)
        val option = prefs.accentColor.firstCached(prefs)
        if (option is app.lawnchair.theme.color.ColorOption.Default) {
            ACCENT
        } else {
            option.colorPreferenceEntry.lightColor(context).takeIf { Color.alpha(it) != 0 } ?: ACCENT
        }
    }.getOrDefault(ACCENT)

    /** Text and glyphs on glass. */
    const val ON_GLASS = 0xFFFFFFFF.toInt()

    /** Dark glyphs (page dots) drawn straight on a light wallpaper. */
    const val ON_LIGHT_WALLPAPER = 0xFF1E1828.toInt()

    /**
     * Glow motion tokens. Everything that opens uses [ENTER] (fast start, long soft
     * landing), everything that closes uses [EXIT]; small pop-ups get [POP].
     */
    /**
     * Glow's type scale (sp). Every Glow surface picks from these instead of its own
     * in-between sizes (14.5, 15.5, 16.5, 21…), so the same role reads the same everywhere.
     */
    object Type {
        /** Page titles (Wallpapers, Wallpaper & themes), like the settings' large title. */
        const val PAGE_TITLE = 28f
        /** Sheet and overlay titles (Customize, Move to folder, a library category). */
        const val SHEET_TITLE = 22f
        /** Card titles (theme names). */
        const val HEADLINE = 18f
        /** List rows, menu items, plain sentences. */
        const val BODY = 16f
        /** Buttons, chips and sheet choices. */
        const val BUTTON = 15f
        /** Secondary lines under a title, quiet links. */
        const val SUBTITLE = 14f
        /** Tabs, tile labels, section letters. */
        const val LABEL = 13f
        /** Small captions under previews, the A–Z index. */
        const val CAPTION = 12f
    }

    /**
     * Glow motion is spring motion, like iOS: every curve is a spring's step response
     * ([GlowSpringInterpolator]), so things leave smoothly, keep their momentum and settle
     * softly. Springs front-load their travel, so the durations are a bit longer than the
     * bezier ones were; the motion still reads as quick.
     */
    object Motion {
        const val SHORT = 220L
        const val MEDIUM = 340L
        const val LONG = 460L

        /** Opening: a lively spring that lands softly (overshoot well under 1%). */
        @JvmField val ENTER: Interpolator = GlowSpringInterpolator(0.86f)

        /** Closing: a critically damped spring, nothing bounces on the way out. */
        @JvmField val EXIT: Interpolator = GlowSpringInterpolator(1f)

        /** Small changes (fades, highlights): critically damped, like EXIT. */
        @JvmField val STANDARD: Interpolator = GlowSpringInterpolator(1f)

        /** Things that pop out (menus, bubbles, the edit menu): a visible little bounce. */
        @JvmField val POP: Interpolator = GlowSpringInterpolator(0.68f)

        /**
         * An app opening from its icon: a spring that lands with a barely visible overshoot
         * (~0.3%), so the window "settles" into the screen instead of braking on a curve.
         */
        @JvmField val APP_OPEN: Interpolator = GlowSpringInterpolator(0.88f)

        /**
         * One timing for everything a folder moves: the panel growing out of its icon, the
         * blurred backdrop and the floating title. They used to run on three clocks (200ms
         * on a material curve, 220ms and a delayed 280ms on springs) and visibly drifted
         * apart, which read as a stutter.
         */
        const val FOLDER_MS = 260L

        /**
         * One timing for the long-press menu's way out: the menu, the backdrop and the
         * lifted icon copy all finish together (the copy used to be cut off mid-move).
         */
        const val MENU_CLOSE_MS = 180L
    }

    /** Minimum touch target recommended by Android accessibility guidelines. */
    const val MIN_TOUCH_DP = 48

    enum class Level(val lightAlpha: Int, val darkAlpha: Int, val strokeAlpha: Int) {
        /** Tiles and cards over the blurred App Library. */
        TILE(40, 70, 34),

        /** Pills: Edit / Done, A–Z, Categories. */
        PILL(70, 150, 90),

        /** Opened category card (25% white left its white names at ~3.4:1 on the library). */
        CARD(40, 96, 50),
    }

    /**
     * Surface of the dark bottom sheets (Customize, Move to folder, welcome, confirmations).
     * Measured on the emulator (no window blur): at 65%, 84% and even 97% the icons and
     * labels under the sheet showed as crisp ghosts between its rows. Without blur the sheet
     * is solid; with blur the little that shows through is smeared and reads as glass.
     */
    @JvmStatic
    fun sheetColor(canBlur: Boolean): Int =
        android.graphics.Color.argb(if (canBlur) 238 else 255, 28, 28, 32)

    /**
     * Window setup shared by every Glow bottom sheet. The sheet window draws under the
     * navigation bar and pads its content by the bar's height, so the glass runs down to
     * the screen edge instead of stopping above the gesture bar with a strip of home
     * screen showing below it.
     */
    @JvmStatic
    fun setUpSheetWindow(dialog: android.app.Dialog, root: View, dim: Float, canBlur: Boolean) {
        val window = dialog.window ?: return
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        window.setLayout(
            android.view.WindowManager.LayoutParams.MATCH_PARENT,
            android.view.WindowManager.LayoutParams.WRAP_CONTENT,
        )
        window.setGravity(Gravity.BOTTOM)
        window.attributes = window.attributes.apply {
            dimAmount = dim
            windowAnimations = com.android.launcher3.R.style.GlowSheetAnimation
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.attributes = window.attributes.apply { fitInsetsTypes = 0 }
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            window.isNavigationBarContrastEnforced = false
            // A floating dialog window doesn't reliably get the navigation bar inset itself
            // (seen on the emulator: the content sat under the bar), so take the bar height
            // from the activity window, and still follow the IME through the dialog's insets.
            val baseBottom = root.paddingBottom
            val navBar = (dialog.ownerActivity ?: (root.context as? android.app.Activity))
                ?.window?.decorView?.rootWindowInsets
                ?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, baseBottom + navBar)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bottom = maxOf(
                    navBar,
                    insets.getInsets(
                        android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.ime(),
                    ).bottom,
                )
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + bottom)
                insets
            }
        }
        if (canBlur && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            window.setBackgroundBlurRadius(dp(root.context, 30))
        }
    }

    fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    fun dp(context: Context, value: Int): Int = dp(context, value.toFloat())

    /** True when the wallpaper behind the launcher is light (dark text would read better). */
    @JvmStatic
    fun isLightWallpaper(context: Context): Boolean =
        runCatching { Themes.getAttrBoolean(context, R.attr.isWorkspaceDarkText) }.getOrDefault(false)

    /** The glass material: translucent gradient fill, top sheen and a light-catching rim. */
    @JvmStatic
    fun drawable(context: Context, radiusPx: Float, level: Level): GlowGlassDrawable =
        GlowGlassDrawable(context, radiusPx, level)

    /** Fill of the glass [level]: white frost on dark wallpapers, a dark tint on light ones. */
    @JvmStatic
    @JvmOverloads
    fun fillColor(level: Level, onLightWallpaper: Boolean, alpha: Float = 1f): Int =
        if (onLightWallpaper) {
            Color.argb((level.darkAlpha * alpha).toInt(), 22, 16, 32)
        } else {
            Color.argb((level.lightAlpha * alpha).toInt(), 255, 255, 255)
        }

    /** The thin light rim every glass surface has. */
    @JvmStatic
    @JvmOverloads
    fun strokeColor(level: Level, alpha: Float = 1f): Int =
        Color.argb((level.strokeAlpha * alpha).toInt(), 255, 255, 255)

    /**
     * A glass pill with a [heightDp] visual height but a touch area of at least 48dp:
     * the background is inset vertically, the view itself stays tall.
     */
    fun pill(
        context: Context,
        label: CharSequence,
        heightDp: Int,
        textSp: Float = 14f,
        bold: Boolean = false,
        realBlur: Boolean = false,
    ): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
            typeface = Typeface.create(if (bold) "sans-serif" else "sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
            letterSpacing = 0.01f
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            val inset = max(0, (dp(context, MIN_TOUCH_DP) - dp(context, heightDp)) / 2)
            // Smoked glass on every wallpaper: one flag per wallpaper can't see that the pill
            // sits on its light part, and white text on white frost is unreadable
            val glass = GlowGlassDrawable(context, dp(context, heightDp) / 2f, Level.PILL, onLight = true)
            setShadowLayer(dp(context, 2).toFloat(), 0f, dp(context, 1).toFloat(), 0x40000000)
            if (realBlur) glass.bindBlur(this)
            // setBackground() replaces the padding with the drawable's, so pad afterwards
            background = InsetDrawable(glass, 0, inset, 0, inset)
            val pad = dp(context, 16)
            setPadding(pad, 0, pad, 0)
            minWidth = dp(context, MIN_TOUCH_DP + 16)
            minHeight = dp(context, MIN_TOUCH_DP)
            minimumHeight = dp(context, MIN_TOUCH_DP)
            isClickable = true
            isFocusable = true
            asButton(this)
        }

    /** TalkBack announces the view as a button. */
    fun asButton(view: View) {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }

    /** TalkBack can jump between headings. */
    fun asHeading(view: View) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            view.isAccessibilityHeading = true
        }
    }

    /** False when the user turned animations off ("Remove animations" in accessibility). */
    fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /** Real-time blur is skipped on low-RAM devices, where it would stutter. */
    fun canAffordBlur(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
}
