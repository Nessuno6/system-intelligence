// Archetype A screen shell: hero header (34.8% of height) that collapses with scroll into a top action pill,
// glass floating bottom bar, progressive edge veils, go-to-top. (references/01 Â§5, 06 Â§3)
package com.nessuno6.systemintelligence.oneui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * @param bottomBar optional floating bar (e.g. OneUiFloatingBottomBar); it is placed for you.
 * @param upIcon chevron-up painter for the go-to-top button (find_icon or ONEUI-FALLBACK expand_less).
 */
@Composable
fun OneUiHeroScaffold(
    title: String,
    subtitle: String? = null,
    actions: List<OneUiAction>,
    upIcon: Painter,
    hazeState: HazeState = remember { HazeState() },
    listState: LazyListState = rememberLazyListState(),
    bottomBar: (@Composable (Modifier) -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().background(c.background)) {
        val heroHeight = maxHeight * OneUiDimens.HeroFraction
        val heroPx = with(LocalDensity.current) { heroHeight.toPx() }
        // 0 = expanded, 1 = collapsed â€” scroll-linked (not timed).
        val collapse by remember {
            derivedStateOf {
                if (listState.firstVisibleItemIndex > 0) 1f
                else (listState.firstVisibleItemScrollOffset / (heroPx - 64f)).coerceIn(0f, 1f)
            }
        }
        val showGoTop by remember { derivedStateOf { listState.firstVisibleItemIndex > 6 } }
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomClear = if (bottomBar != null) OneUiDimens.BottomNavHeight + OneUiDimens.BottomNavOffset + 64.dp else 40.dp

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().hazeSource(hazeState),
            contentPadding = PaddingValues(start = OneUiDimens.PageMargin, end = OneUiDimens.PageMargin, bottom = navBottom + bottomClear),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(key = "oneui-hero") {
                Box(Modifier.fillMaxWidth().height(heroHeight)) {
                    Column(
                        Modifier.align(Alignment.Center).graphicsLayer {
                            val s = 1f - 0.4f * collapse; scaleX = s; scaleY = s
                            alpha = (1f - collapse * 1.6f).coerceIn(0f, 1f)
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(title, style = OneUi.type.hero, color = c.onSurface, textAlign = TextAlign.Center)
                        if (subtitle != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(subtitle, style = OneUi.type.heroSubtitle, color = c.onSurfaceVariant)
                        }
                    }
                    // Action row at the bottom of the hero (plain icons; docks into the pill on collapse).
                    Row(
                        Modifier.align(Alignment.BottomEnd).height(OneUiDimens.ToolbarHeight).padding(end = 2.dp)
                            .graphicsLayer { alpha = 1f - collapse },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        actions.forEach { a ->
                            Box(Modifier.size(OneUiDimens.ActionSlot).recoilClickable(RecoilKind.Button, CircleShape, onClick = a.onClick), contentAlignment = Alignment.Center) {
                                Icon(a.icon, a.label, tint = c.onSurface, modifier = Modifier.size(OneUiDimens.IconSize))
                            }
                        }
                    }
                }
            }
            content()
        }

        OneUiTopEdgeVeil(hazeState, Modifier.align(Alignment.TopCenter))
        if (bottomBar != null) OneUiBottomEdgeVeil(hazeState, Modifier.align(Alignment.BottomCenter))

        // Top action pill fades in during the last 30% of the collapse.
        val pillAlpha = ((collapse - 0.7f) / 0.3f).coerceIn(0f, 1f)
        if (pillAlpha > 0f) {
            OneUiTopActionPill(
                actions, hazeState,
                Modifier.align(Alignment.TopEnd).statusBarsPadding()
                    .padding(top = OneUiDimens.TopPillTopOffset, end = OneUiDimens.TopPillEndMargin)
                    .graphicsLayer { alpha = pillAlpha },
            )
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            OneUiGoToTop(showGoTop, upIcon, hazeState) { scope.launch { listState.animateScrollToItem(0) } }
            Spacer(Modifier.height(8.dp))
            if (bottomBar != null) {
                bottomBar(Modifier.padding(bottom = OneUiDimens.BottomNavOffset))
            }
        }
    }
}


