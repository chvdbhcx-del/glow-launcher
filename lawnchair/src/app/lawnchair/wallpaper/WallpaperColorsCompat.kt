package app.lawnchair.wallpaper

import androidx.annotation.IntDef

data class WallpaperColorsCompat(
    val primaryColor: Int,
    @ColorsHints val colorHints: Int,
    /** Glow: the wallpaper's most vivid colour, ready to use as an accent (see GlowWallpaperAccent). */
    val accentColor: Int = primaryColor,
) {

    companion object {

        const val HINT_SUPPORTS_DARK_TEXT = 1 shl 0
        const val HINT_SUPPORTS_DARK_THEME = 1 shl 1

        @IntDef(
            value = [HINT_SUPPORTS_DARK_TEXT, HINT_SUPPORTS_DARK_THEME],
            flag = true,
        )
        @Retention(
            AnnotationRetention.SOURCE,
        )
        annotation class ColorsHints
    }
}
