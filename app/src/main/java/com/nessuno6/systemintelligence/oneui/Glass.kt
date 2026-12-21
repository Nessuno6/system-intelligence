// One UI in-app glass + progressive edge veils (references/05 Â§A, Â§B).
// Dependency: implementation("dev.chrisbanes.haze:haze:1.7.3")   (Haze 1.x API: hazeSource / hazeEffect)
package com.nessuno6.systemintelligence.oneui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/** Blur radius for in-app glass. MEASURED range 20â€“30dp; exact value is in Samsung code, not resources. */
val OneUiGlassBlur: Dp = 24.dp

@Composable
fun oneUiGlassStyle(): HazeStyle {
    val c = OneUi.colors
    return HazeStyle(
        backgroundColor = c.background,
        tints = listOfNotNull(HazeTint(c.glass), if (c.isDark) HazeTint(c.glassTint) else null),
        blurRadius = OneUiGlassBlur,
        noiseFactor = 0f,
        // Used when blur is unavailable (API < 31 / blur disabled): non-blur alpha md = 0.92 [DECODED]
        fallbackTint = HazeTint(c.surface.copy(alpha = 0.92f)),
    )
}

/**
 * Glass for any floating element (bottom nav, top action pill, input pill, FAB, go-to-top, toast).
 * The scrolling content must be marked with Modifier.hazeSource(hazeState).
 */
@Composable
fun Modifier.oneUiGlass(hazeState: HazeState, shape: Shape, elevation: Dp = OneUiDimens.ElevationMd): Modifier {
    val c = OneUi.colors
    val style = oneUiGlassStyle()
    return this
        .shadow(
            elevation = if (c.isDark) 0.dp else elevation, shape = shape, clip = false,
            ambientColor = Color.Black.copy(alpha = 0.06f), spotColor = Color.Black.copy(alpha = 0.10f),
        )
        .clip(shape)
        .hazeEffect(state = hazeState, style = style)
        .border(
            width = 1.dp, shape = shape,
            brush = if (c.isDark) Brush.verticalGradient(listOf(c.glassRim, Color.Transparent)) // light top edge in dark
            else Brush.linearGradient(listOf(c.glassRim, c.glassRim)),
        )
}

/** No-Haze fallback (e.g. previews, tier-3): opaque-ish fill with the same rim + shadow. */
@Composable
fun Modifier.oneUiGlassFallback(shape: Shape, elevation: Dp = OneUiDimens.ElevationMd): Modifier {
    val c = OneUi.colors
    return this
        .shadow(if (c.isDark) 0.dp else elevation, shape, clip = false, ambientColor = Color.Black.copy(.06f), spotColor = Color.Black.copy(.10f))
        .clip(shape)
        .background(c.surface.copy(alpha = 0.92f))
        .border(1.dp, c.glassRim, shape)
}

/** Bottom progressive veil (â‰ˆ117dp): blur + background scrim ramping to the edge. Place at BottomCenter over content. */
@Composable
fun OneUiBottomEdgeVeil(hazeState: HazeState, modifier: Modifier = Modifier, height: Dp = OneUiDimens.EdgeVeilBottom) {
    val bg = OneUi.colors.background
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .hazeEffect(state = hazeState) {
                blurRadius = OneUiGlassBlur
                backgroundColor = bg
                progressive = HazeProgressive.verticalGradient(startIntensity = 0f, endIntensity = 1f)
            }
            .background(Brush.verticalGradient(0f to bg.copy(alpha = 0f), 0.6f to bg.copy(alpha = 0.55f), 1f to bg.copy(alpha = 0.92f)))
    )
}

/** Top progressive veil: status bar + â‰ˆ35dp. Place at TopCenter over content. */
@Composable
fun OneUiTopEdgeVeil(hazeState: HazeState, modifier: Modifier = Modifier) {
    val bg = OneUi.colors.background
    Column(
        modifier
            .fillMaxWidth()
            .hazeEffect(state = hazeState) {
                blurRadius = OneUiGlassBlur
                backgroundColor = bg
                progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f)
            }
            .background(Brush.verticalGradient(0f to bg.copy(alpha = 0.9f), 0.5f to bg.copy(alpha = 0.6f), 1f to bg.copy(alpha = 0f)))
    ) {
        Box(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Box(Modifier.height(OneUiDimens.EdgeVeilTopExtra))
    }
}


