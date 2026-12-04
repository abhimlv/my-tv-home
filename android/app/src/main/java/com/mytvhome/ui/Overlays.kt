package com.mytvhome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.mytvhome.Backgrounds
import com.mytvhome.Bg
import com.mytvhome.HomeState
import com.mytvhome.TvApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val CardShape = RoundedCornerShape(12.dp)

/** Dims the home screen behind an overlay; Back closes it (focus returns to the opener). */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun Scrim(onClose: () -> Unit, align: Alignment, dim: Float = 0.45f, content: @Composable () -> Unit) {
    BackHandler(onBack = onClose)
    // A closed focus group: D-pad focus can never leave the overlay for the (hidden) home-screen
    // buttons behind it. Only Back closes the overlay.
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = dim))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = align,
    ) { content() }
}

@Composable
private fun Title(t: String, sub: String? = null) {
    Text(t, style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Medium))
    if (sub != null) Text(sub, style = TextStyle(color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp),
        modifier = Modifier.padding(top = 2.dp))
}

@Composable
fun BackgroundPicker(
    state: HomeState, onPick: (Bg) -> Unit, onToggleRotate: () -> Unit, onToggleTransitions: () -> Unit, onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val first = remember { FocusRequester() }
    val thumbs by produceState<Map<String, ImageBitmap>>(emptyMap(), state.bgList) {
        value = withContext(Dispatchers.IO) { state.bgList.associate { it.id to Backgrounds.thumb(ctx, it) } }
    }
    LaunchedEffect(thumbs.isNotEmpty()) { if (thumbs.isNotEmpty()) { delay(30); runCatching { first.requestFocus() } } }

    Scrim(onClose, Alignment.BottomCenter) {
        Column(Modifier.padding(horizontal = 48.dp, vertical = 30.dp).fillMaxWidth().glass(darken = 0.35f).padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Title("Backgrounds", "Select a photo to apply it · Back to close") }
                Chip(if (state.rotateDaily) "Rotate daily: On" else "Rotate daily: Off", selected = state.rotateDaily) { onToggleRotate() }
                Chip(if (state.transitions) "Transitions: On" else "Transitions: Off", selected = state.transitions) { onToggleTransitions() }
            }
            Spacer(Modifier.height(16.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp)) {
                itemsIndexed(state.bgList, key = { _, b -> b.id }) { i, b ->
                    val current = state.bg?.bg?.id == b.id
                    Column {
                        Surface(
                            onClick = { onPick(b) },
                            modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).size(200.dp, 112.dp),
                            shape = ClickableSurfaceDefaults.shape(CardShape),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
                            border = ClickableSurfaceDefaults.border(
                                border = if (current) Border(BorderStroke(2.dp, Color.White.copy(alpha = 0.7f)), shape = CardShape) else Border.None,
                                focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = CardShape)),
                            colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF26313B), focusedContainerColor = Color(0xFF26313B)),
                        ) {
                            thumbs[b.id]?.let { Image(it, b.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        Text((if (current) "✓ " else "") + b.name, color = Color.White, fontSize = 13.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(200.dp).padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun AllApps(state: HomeState, onLaunch: (TvApp) -> Boolean, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    val apps = state.ordered
    LaunchedEffect(Unit) { delay(30); runCatching { first.requestFocus() } }
    // Larger than the dock (48 dp side margins) on every side so no home-screen edge peeks out.
    Scrim(onClose, Alignment.Center, dim = 0.7f) {
        Column(Modifier.padding(horizontal = 34.dp, vertical = 18.dp).fillMaxSize().glass(darken = 0.45f).padding(22.dp)) {
            Title("All apps", "${apps.size} apps installed · hidden apps are shown dimmed")
            Spacer(Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(10.dp),
            ) {
                itemsIndexed(apps, key = { _, a -> a.pkg }) { i, app ->
                    Column {
                        AppTile(app, hidden = app.pkg in state.hidden, grabbed = false, width = 148,
                            modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                            onClick = { onLaunch(app) })
                        Text(app.label, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(148.dp).padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun AppActions(state: HomeState, onClose: () -> Unit) {
    val pkg = state.actionApp
    val app = state.ordered.firstOrNull { it.pkg == pkg }
    if (pkg == null || app == null) { LaunchedEffect(Unit) { onClose() }; return }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(30); runCatching { first.requestFocus() } }
    val hidden = pkg in state.hidden
    Scrim(onClose, Alignment.Center) {
        Column(Modifier.width(460.dp).glass(darken = 0.4f).padding(24.dp)) {
            Title(app.label, if (hidden) "Hidden from the dock" else "Shown in the dock")
            Spacer(Modifier.height(18.dp))
            Row {
                ActionButton("Move", first) { state.grabbed = pkg; onClose() }
                ActionButton(if (hidden) "Show in dock" else "Hide from dock") { state.toggleHidden(pkg); onClose() }
                ActionButton("Cancel") { onClose() }
            }
        }
    }
}

@Composable
fun MorePanel(
    state: HomeState, onOpenAccessibility: () -> Unit, onOpenSettings: () -> Unit, onOpenStockHome: () -> Unit, onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    var showCredits by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(30); runCatching { first.requestFocus() } }
    Scrim(onClose, Alignment.CenterEnd) {
        Column(Modifier.padding(end = 48.dp).width(420.dp).glass(darken = 0.4f).padding(24.dp)) {
            Title("More")
            Spacer(Modifier.height(14.dp))
            ActionButton("Android settings", first, wide = true) { onClose(); onOpenSettings() }
            if (state.stockHomeEnabled) {
                ActionButton("Open Google TV home", wide = true) { onClose(); onOpenStockHome() }
            } else {
                Text("Google TV home is disabled; TV Home is the Home app. To restore it: Settings › Apps › See all apps › " +
                    "Show system apps › Android TV Home › Enable.",
                    color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
            ActionButton(if (state.homeKeyOn) "Home button opens TV Home: On" else "Home button opens TV Home: Off", wide = true) { onClose(); onOpenAccessibility() }
            if (!state.homeKeyOn) Text("To turn it on: Settings › Device Preferences › Accessibility › TV Home – Home button › Enable",
                color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
            ActionButton(if (showCredits) "Hide credits" else "Photo & data credits", wide = true) { showCredits = !showCredits }
            if (showCredits) {
                Spacer(Modifier.height(8.dp))
                state.bgList.forEach {
                    Text("${it.name} — ${it.credit} (Wikimedia Commons)", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                }
                Text("Weather data by Open-Meteo.com (CC BY 4.0)", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun ActionButton(label: String, requester: FocusRequester? = null, wide: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = (requester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .padding(end = if (wide) 0.dp else 12.dp, bottom = if (wide) 10.dp else 0.dp)
            .then(if (wide) Modifier.fillMaxWidth() else Modifier),
        shape = ClickableSurfaceDefaults.shape(CardShape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.12f), focusedContainerColor = Color.White,
            contentColor = Color.White, focusedContentColor = Color(0xFF111418)),
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
    }
}
