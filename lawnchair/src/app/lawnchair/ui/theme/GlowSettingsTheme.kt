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

package app.lawnchair.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

/**
 * The Glow look of the settings screens: the same neutral graphite night and frosted
 * cards as the launcher's glass (App Library, sheets, menus), with the theme accent for
 * highlights. It used to be a violet night with pink corner glows, which clashed with the
 * neutral glass everywhere else.
 */
object GlowSettingsColors {
    val Base = Color(0xFF0E0E11)

    /** Frosted card fill and its hairline rim. */
    val Card = Color(0x17FFFFFF)
    val CardPressed = Color(0x29FFFFFF)
    val CardRim = Color(0x1AFFFFFF)

    val Accent = Color(0xFFB48CFF)
    val OnAccent = Color(0xFF14101C)
    val Text = Color(0xFFF5F5F7)
    val TextSecondary = Color(0xFFA1A1AA)
}

/** One fixed dark palette: the glass needs a dark night behind it to read as glass. */
fun glowColorScheme(accent: Color = GlowSettingsColors.Accent): ColorScheme = darkColorScheme(
    primary = accent,
    onPrimary = GlowSettingsColors.OnAccent,
    primaryContainer = accent.copy(alpha = 0.28f).compositeOver(GlowSettingsColors.Base),
    onPrimaryContainer = GlowSettingsColors.Text,
    inversePrimary = accent,
    secondary = accent,
    onSecondary = GlowSettingsColors.OnAccent,
    secondaryContainer = Color(0xFF2C2C31),
    onSecondaryContainer = GlowSettingsColors.Text,
    tertiary = accent,
    onTertiary = GlowSettingsColors.OnAccent,
    tertiaryContainer = Color(0xFF2C2C31),
    onTertiaryContainer = GlowSettingsColors.Text,
    background = GlowSettingsColors.Base,
    onBackground = GlowSettingsColors.Text,
    surface = GlowSettingsColors.Base,
    onSurface = GlowSettingsColors.Text,
    surfaceVariant = Color(0xFF26262B),
    onSurfaceVariant = GlowSettingsColors.TextSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFEDEDF0),
    inverseOnSurface = Color(0xFF1C1C20),
    outline = Color(0xFF6E6E76),
    outlineVariant = Color(0xFF34343A),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF34343A),
    surfaceDim = Color(0xFF0A0A0C),
    surfaceContainerLowest = Color(0xFF0A0A0C),
    surfaceContainerLow = Color(0xFF16161A),
    surfaceContainer = Color(0xFF1C1C20),
    surfaceContainerHigh = Color(0xFF242428),
    surfaceContainerHighest = Color(0xFF2C2C31),
)

/** Plain graphite night, with one faint light from the top so it isn't a flat slab. */
fun Modifier.glowSettingsBackground(): Modifier = this
    .background(GlowSettingsColors.Base)
    .drawBehind {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(w * 0.5f, -h * 0.1f),
                radius = maxOf(w, h) * 0.7f,
            ),
        )
    }

/** Hairline light rim of a glass card. */
fun Modifier.glowCardRim(shape: androidx.compose.ui.graphics.Shape): Modifier =
    border(androidx.compose.ui.unit.Dp.Hairline, GlowSettingsColors.CardRim, shape)
