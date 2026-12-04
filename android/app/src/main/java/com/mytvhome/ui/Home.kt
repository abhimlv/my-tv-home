package com.mytvhome.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.mytvhome.Bg
import com.mytvhome.HomeState
import com.mytvhome.Overlay
import com.mytvhome.TvApp
import com.mytvhome.Weather
import com.mytvhome.WeatherNow
import com.mytvhome.AirNow
import com.mytvhome.NowPlaying
import com.mytvhome.Prefs
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JTextStyle
import java.util.Locale

val Soft = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 2f), 14f)
private val TileShape = RoundedCornerShape(10.dp)
private val Pill = RoundedCornerShape(50)

/** Everything the UI can ask the activity to do. */
interface HomeActions {
    fun launch(app: TvApp): Boolean
    fun pickBg(bg: Bg)
    fun toggleTransitions()
    fun toggleRotate()
    fun toggleBedtime()
    fun openAccessibility()
    fun openSettings()
    fun openStockHome()
    fun openNotificationAccess()
    fun setSleep(minutes: Int)
    fun openGoogleTvSettings()
    fun mediaPlayPause()
    fun mediaNext()
    fun mediaOpen()
    fun startPairing()
    fun stopPairing()
    fun forgetPhones()
    fun refreshPhones()
    fun freeMemory()
    fun toggleAutoClean()
}

@Composable
fun HomeScreen(state: HomeState, isHomeTask: () -> Boolean, actions: HomeActions) {
    // Minute ticker: bedtime dimming and the sleep-timer countdown.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); nowMs = System.currentTimeMillis() } }
    LaunchedEffect(state.sleepAt) { nowMs = System.currentTimeMillis() }
    val night = state.bedtime && remember(nowMs) { Prefs.isNight() }
    val sleepLeftMin = if (state.sleepAt > nowMs) ((state.sleepAt - nowMs + 59_999) / 60_000).toInt() else 0

    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val tileFocus = remember { HashMap<String, FocusRequester>() }
    fun fr(pkg: String) = tileFocus.getOrPut(pkg) { FocusRequester() }
    val chipBg = remember { FocusRequester() }
    val chipArrange = remember { FocusRequester() }
    val chipAll = remember { FocusRequester() }
    val chipMore = remember { FocusRequester() }
    var opener by remember { mutableStateOf<FocusRequester?>(null) }
    var focusedLabel by remember { mutableStateOf("") }
    var dockFocused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val dockApps = if (state.arranging) state.ordered else state.visible

    // As the HOME activity, Back on the root screen does nothing (no exit to a blank state).
    BackHandler(enabled = state.overlay == Overlay.None && !state.arranging && isHomeTask()) { }
    BackHandler(enabled = state.arranging && state.overlay == Overlay.None) {
        state.arranging = false; state.grabbed = null
        runCatching { chipArrange.requestFocus() }
    }

    // Initial focus, and reset when Home is pressed while we are on top.
    LaunchedEffect(dockApps.isNotEmpty(), state.homeTick) {
        if (dockApps.isNotEmpty()) {
            listState.scrollToItem(0)
            delay(50)
            runCatching { fr(dockApps.first().pkg).requestFocus() }
        }
    }
    // Overlay closed -> return focus to whatever opened it.
    LaunchedEffect(state.overlay) {
        if (state.overlay == Overlay.None) opener?.let { delay(30); runCatching { it.requestFocus() } }
    }

    CompositionLocalProvider(LocalGlass provides GlassSource(state.bg?.blurred, rootSize, if (night) 0.3f else 0f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { rootSize = it }) {
            // Background photo
            Crossfade(
                targetState = state.bg,
                animationSpec = if (state.transitions) tween(700) else snap(),
                label = "bg",
            ) { b ->
                if (b != null) Image(b.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            // Scrims for legibility over any photo
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.30f), 0.35f to Color.Transparent,
                0.5f to Color.Transparent, 0.75f to Color.Black.copy(alpha = 0.35f), 1f to Color.Black.copy(alpha = 0.7f))))
            if (night) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)))   // bedtime

            Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 30.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Clock(Modifier)
                        state.nowPlaying?.let { np ->
                            NowPlayingCard(np, state.apps.firstOrNull { it.pkg == np.pkg }, actions)
                        }
                    }
                    WeatherCard(state.weather, state.air, state.weatherAt, state.weatherFailing)
                }
                Spacer(Modifier.weight(1f))

                // Status / actions row
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state.arranging) "Select an app to move or hide it  ·  Back when done" else if (dockFocused) focusedLabel else "",
                        style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, shadow = Soft),
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (!state.homeKeyOn && state.stockHomeEnabled && !state.arranging) {
                        // Never fail silently: if the Home-button service is off (e.g. after a force-stop),
                        // say so and offer the way to turn it back on.
                        Chip("Home button is off · Fix", selected = true) { opener = chipMore; state.overlay = Overlay.More }
                    }
                    if (sleepLeftMin > 0 && !state.arranging) {
                        Chip("Sleep in $sleepLeftMin min", selected = true) { opener = chipMore; state.overlay = Overlay.More }
                    }
                    if (state.arranging) {
                        Chip("Done", chipArrange) { state.arranging = false; state.grabbed = null }
                    } else {
                        Chip("Backgrounds", chipBg) { opener = chipBg; state.overlay = Overlay.Backgrounds }
                        Chip("Arrange", chipArrange) { state.arranging = true }
                        Chip("All apps", chipAll) { opener = chipAll; state.overlay = Overlay.AllApps }
                        Chip("More", chipMore) { opener = chipMore; state.overlay = Overlay.More }
                    }
                }

                // Dock
                Box(Modifier.fillMaxWidth().height(122.dp).onFocusChanged { dockFocused = it.hasFocus }) {
                    Box(Modifier.matchParentSize().glass())
                    LazyRow(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        itemsIndexed(dockApps, key = { _, a -> a.pkg }) { index, app ->
                            val grabbed = state.grabbed == app.pkg
                            AppTile(
                                app = app,
                                hidden = app.pkg in state.hidden,
                                grabbed = grabbed,
                                modifier = Modifier
                                    .focusRequester(fr(app.pkg))
                                    .onFocusChanged { if (it.isFocused) focusedLabel = app.label }
                                    .onPreviewKeyEvent { e ->
                                        if (!grabbed || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when (e.key) {
                                            Key.DirectionLeft -> { state.move(app.pkg, -1); true }
                                            Key.DirectionRight -> { state.move(app.pkg, +1); true }
                                            Key.DirectionCenter, Key.Enter, Key.Back -> { state.grabbed = null; true }
                                            Key.DirectionUp, Key.DirectionDown -> true
                                            else -> false
                                        }
                                    },
                                onClick = {
                                    if (state.arranging) {
                                        if (!grabbed) { opener = fr(app.pkg); state.actionApp = app.pkg; state.overlay = Overlay.AppActions }
                                    } else actions.launch(app)
                                },
                                onLongClick = {
                                    opener = fr(app.pkg); state.arranging = true
                                    state.actionApp = app.pkg; state.overlay = Overlay.AppActions
                                },
                            )
                            if (grabbed) LaunchedEffect(index) {
                                listState.animateScrollToItem((index - 2).coerceAtLeast(0))
                                runCatching { fr(app.pkg).requestFocus() }
                            }
                        }
                    }
                }
                state.bg?.let {
                    Text("${it.bg.creditLine}  ·  Weather: Open-Meteo",
                        style = TextStyle(color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp, shadow = Soft),
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp), maxLines = 1)
                }
            }

            when (state.overlay) {
                Overlay.Backgrounds -> BackgroundPicker(state, actions) { state.overlay = Overlay.None }
                Overlay.AllApps -> AllApps(state, actions::launch) { state.overlay = Overlay.None }
                Overlay.More -> MorePanel(state, actions, sleepLeftMin,
                    openPhone = { state.overlay = Overlay.Phone }) { state.overlay = Overlay.None }
                Overlay.Phone -> PhonePanel(state, actions) { actions.stopPairing(); state.overlay = Overlay.None }
                Overlay.AppActions -> AppActions(state) { state.overlay = Overlay.None }
                Overlay.None -> {}
            }
        }
    }
}

@Composable
fun AppTile(
    app: TvApp, hidden: Boolean, grabbed: Boolean, modifier: Modifier = Modifier,
    width: Int = 150, onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        interactionSource = interaction,
        modifier = modifier.size(width.dp, (width * 9 / 16).dp).alpha(if (hidden) 0.4f else if (app.dim) 0.6f else 1f),
        shape = ClickableSurfaceDefaults.shape(TileShape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = if (grabbed) 1.16f else 1.1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0xFF26313B), focusedContainerColor = Color(0xFF26313B),
            contentColor = Color.White, focusedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (grabbed) Border(BorderStroke(3.dp, Color(0xFFFFD27A)), shape = TileShape) else Border.None,
            focusedBorder = Border(BorderStroke(3.dp, if (grabbed) Color(0xFFFFD27A) else Color.White), shape = TileShape),
        ),
    ) {
        Image(app.banner, app.label, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        // Two-tone focus ring: the white outer ring stays visible on dark banners, the dark inner
        // line keeps it visible on white banners (e.g. Netflix, YouTube).
        if (focused) Box(Modifier.fillMaxSize().padding(3.dp).border(2.dp, Color(0xFF0E1216), RoundedCornerShape(8.dp)))
        if (!app.isBanner) {
            Text(app.label, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp, start = 6.dp, end = 6.dp))
        }
        if (hidden) {
            Text("Hidden", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.6f), Pill).padding(horizontal = 8.dp, vertical = 2.dp))
        }
        if (grabbed) {
            Text("◀  move  ▶", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                    .background(Color(0xFFFFD27A), Pill).padding(horizontal = 8.dp, vertical = 2.dp))
        }
    }
}

@Composable
fun Chip(label: String, requester: FocusRequester? = null, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = (requester?.let { Modifier.focusRequester(it) } ?: Modifier).padding(start = 10.dp),
        shape = ClickableSurfaceDefaults.shape(Pill),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.45f),
            focusedContainerColor = Color.White,
            contentColor = Color.White, focusedContentColor = Color(0xFF111418),
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)), shape = Pill),
        ),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

@Composable
private fun Clock(modifier: Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(60_000L - (System.currentTimeMillis() % 60_000L) + 50)
        }
    }
    val h24 = DateFormat.is24HourFormat(ctx)
    val time = now.format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm"))
    val ampm = if (h24) "" else now.format(DateTimeFormatter.ofPattern("a", Locale.getDefault())).uppercase()
    val date = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()))
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(time, style = TextStyle(color = Color.White, fontSize = 92.sp, fontWeight = FontWeight.Light, shadow = Soft, letterSpacing = (-2).sp))
            if (ampm.isNotEmpty()) Text(ampm, style = TextStyle(color = Color.White.copy(alpha = 0.85f), fontSize = 22.sp, shadow = Soft),
                modifier = Modifier.padding(start = 8.dp, bottom = 20.dp))
        }
        Text(date, style = TextStyle(color = Color.White.copy(alpha = 0.92f), fontSize = 22.sp, fontWeight = FontWeight.Normal, shadow = Soft),
            modifier = Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun WeatherCard(w: WeatherNow?, air: AirNow?, at: Long, failing: Boolean) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) { while (true) { now = System.currentTimeMillis(); delay(60_000) } }
    Column(Modifier.width(290.dp).glass().padding(horizontal = 20.dp, vertical = 16.dp)) {
        if (w == null) {
            Text("Weather", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(if (failing) "Offline — no forecast cached yet" else "Loading…", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
            return@Column
        }
        Text(w.city.uppercase(), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${w.temp.toInt()}°", color = Color.White, fontSize = 50.sp, fontWeight = FontWeight.Light)
            Spacer(Modifier.width(12.dp))
            WeatherIcon(w.code, w.isDay, 40)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(Weather.label(w.code), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Feels ${w.feels.toInt()}°  ·  ${w.humidity}%", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(8.dp).fillMaxWidth())
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.15f)))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            w.days.drop(1).take(3).forEach { d ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(d.date.dayOfWeek.getDisplayName(JTextStyle.SHORT, Locale.getDefault()), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                    WeatherIcon(d.code, true, 22)
                    Text("${d.max.toInt()}° / ${d.min.toInt()}°", color = Color.White, fontSize = 13.sp)
                }
            }
        }
        val ctx = LocalContext.current
        val tf = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm")
        if (w.sunrise != null || air != null) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (w.sunrise != null && w.sunset != null) {
                    SunGlyph(up = true); Text(" ${w.sunrise.format(tf)}", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                    Spacer(Modifier.width(10.dp))
                    SunGlyph(up = false); Text(" ${w.sunset.format(tf)}", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                if (air != null) {
                    val c = Color(air.color)
                    Text("AQI ${air.aqi} · ${air.category}", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = if (air.aqi in 101..300) Color(0xFF1A1A1A) else Color.White,
                        modifier = Modifier.background(c, Pill).padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
        }
        w.rain?.let { r ->
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                WeatherIcon(61, true, 18)
                Text("  Rain likely around ${r.at.format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h a"))} · ${r.probability}%",
                    color = Color(0xFFBFE3FF), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        val ageMin = ((now - at) / 60_000).coerceAtLeast(0)
        val updated = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"))
        val status = when {
            ageMin > 120 || failing -> "Offline · last updated $updated"
            else -> "Updated $updated"
        }
        Text(status, color = Color.White.copy(alpha = if (ageMin > 120 || failing) 0.9f else 0.5f), fontSize = 11.sp,
            modifier = Modifier.padding(top = 8.dp))
    }
}

/** Tiny vector weather glyphs drawn on a Canvas (no icon library needed). */
@Composable
fun WeatherIcon(code: Int, day: Boolean, sizeDp: Int) {
    Canvas(Modifier.size(sizeDp.dp)) {
        val s = size.minDimension
        val sun = Color(0xFFFFD27A); val cloud = Color.White.copy(alpha = 0.92f); val rain = Color(0xFF9CD3FF)
        fun drawCloud(cx: Float, cy: Float, k: Float) {
            drawCircle(cloud, s * 0.18f * k, Offset(cx - s * 0.14f * k, cy))
            drawCircle(cloud, s * 0.24f * k, Offset(cx + s * 0.04f * k, cy - s * 0.08f * k))
            drawCircle(cloud, s * 0.17f * k, Offset(cx + s * 0.22f * k, cy + s * 0.01f * k))
            drawRect(cloud, Offset(cx - s * 0.14f * k, cy), androidx.compose.ui.geometry.Size(s * 0.36f * k, s * 0.18f * k))
        }
        fun drawSunOrMoon(c: Offset, r: Float) {
            if (day) {
                drawCircle(sun, r, c)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val d1 = r * 1.35f; val d2 = r * 1.75f
                    drawLine(sun, Offset(c.x + d1 * kotlin.math.cos(a).toFloat(), c.y + d1 * kotlin.math.sin(a).toFloat()),
                        Offset(c.x + d2 * kotlin.math.cos(a).toFloat(), c.y + d2 * kotlin.math.sin(a).toFloat()), strokeWidth = s * 0.05f)
                }
            } else {
                drawCircle(Color(0xFFE8E4D8), r, c)
                drawCircle(Color(0xFF2A3440), r * 0.85f, Offset(c.x + r * 0.45f, c.y - r * 0.3f))
            }
        }
        when (code) {
            0, 1 -> drawSunOrMoon(center, s * 0.22f)
            2 -> { drawSunOrMoon(Offset(s * 0.38f, s * 0.36f), s * 0.16f); drawCloud(s * 0.52f, s * 0.6f, 0.85f) }
            3, 45, 48 -> drawCloud(s * 0.48f, s * 0.52f, 1f)
            in 95..99 -> {
                drawCloud(s * 0.48f, s * 0.42f, 1f)
                drawLine(sun, Offset(s * 0.5f, s * 0.62f), Offset(s * 0.4f, s * 0.82f), strokeWidth = s * 0.07f)
                drawLine(sun, Offset(s * 0.4f, s * 0.82f), Offset(s * 0.55f, s * 0.8f), strokeWidth = s * 0.07f)
                drawLine(sun, Offset(s * 0.55f, s * 0.8f), Offset(s * 0.46f, s * 0.97f), strokeWidth = s * 0.07f)
            }
            else -> {                                         // drizzle / rain / showers / snow
                drawCloud(s * 0.48f, s * 0.42f, 1f)
                val snow = code in 71..77 || code == 85 || code == 86
                for (i in 0..2) {
                    val x = s * (0.32f + i * 0.17f)
                    if (snow) drawCircle(Color.White, s * 0.045f, Offset(x, s * 0.8f))
                    else drawLine(rain, Offset(x, s * 0.7f), Offset(x - s * 0.06f, s * 0.9f), strokeWidth = s * 0.06f)
                }
            }
        }
        if (code == 45 || code == 48) for (i in 0..1) drawLine(cloud, Offset(s * 0.2f, s * (0.8f + i * 0.1f)), Offset(s * 0.8f, s * (0.8f + i * 0.1f)), strokeWidth = s * 0.05f)
    }
}


@Composable
private fun SunGlyph(up: Boolean) {
    Canvas(Modifier.size(14.dp)) {
        val s = size.minDimension
        val sun = Color(0xFFFFD27A)
        drawLine(Color.White.copy(alpha = 0.6f), Offset(0f, s * 0.78f), Offset(s, s * 0.78f), strokeWidth = s * 0.08f)
        drawArc(sun, 180f, 180f, true, Offset(s * 0.2f, s * 0.38f), androidx.compose.ui.geometry.Size(s * 0.6f, s * 0.6f))
        val y0 = if (up) s * 0.32f else s * 0.02f; val y1 = if (up) s * 0.02f else s * 0.32f
        drawLine(sun, Offset(s / 2, y0), Offset(s / 2, y1), strokeWidth = s * 0.09f)
        drawLine(sun, Offset(s / 2, y1), Offset(s * 0.36f, y1 + (if (up) 1 else -1) * s * 0.13f), strokeWidth = s * 0.09f)
        drawLine(sun, Offset(s / 2, y1), Offset(s * 0.64f, y1 + (if (up) 1 else -1) * s * 0.13f), strokeWidth = s * 0.09f)
    }
}

/** What is playing in another app (needs notification access), with play/pause and next. */
@Composable
private fun NowPlayingCard(np: NowPlaying, app: TvApp?, actions: HomeActions) {
    val art = remember(np.art) { np.art?.asImageBitmap() }
    Row(
        Modifier.padding(top = 16.dp).width(430.dp).glass(RoundedCornerShape(18.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF26313B))) {
            when {
                art != null -> Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                app != null -> Image(app.banner, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(((if (np.playing) "NOW PLAYING" else "PAUSED") + (app?.let { "  ·  ${it.label.uppercase()}" } ?: "")),
                color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp, maxLines = 1)
            Text(np.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (np.subtitle.isNotBlank()) Text(np.subtitle, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        MediaButton(if (np.playing) MediaGlyph.Pause else MediaGlyph.Play) { actions.mediaPlayPause() }
        if (np.canSkip) MediaButton(MediaGlyph.Next) { actions.mediaNext() }
        MediaButton(MediaGlyph.Open) { actions.mediaOpen() }
    }
}

private enum class MediaGlyph { Play, Pause, Next, Open }

@Composable
private fun MediaButton(g: MediaGlyph, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        onClick = onClick, interactionSource = interaction,
        modifier = Modifier.padding(start = 6.dp).size(40.dp),
        shape = ClickableSurfaceDefaults.shape(Pill),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.White.copy(alpha = 0.14f), focusedContainerColor = Color.White),
    ) {
        val c = if (focused) Color(0xFF111418) else Color.White
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            val s = size.minDimension
            fun tri(x0: Float, x1: Float) = androidx.compose.ui.graphics.Path().apply {
                moveTo(x0, 0f); lineTo(x1, s / 2); lineTo(x0, s); close() }
            when (g) {
                MediaGlyph.Play -> drawPath(tri(s * 0.15f, s * 0.95f), c)
                MediaGlyph.Pause -> { drawRect(c, Offset(s * 0.12f, 0f), androidx.compose.ui.geometry.Size(s * 0.28f, s))
                    drawRect(c, Offset(s * 0.6f, 0f), androidx.compose.ui.geometry.Size(s * 0.28f, s)) }
                MediaGlyph.Next -> { drawPath(tri(0f, s * 0.62f), c)
                    drawRect(c, Offset(s * 0.7f, 0f), androidx.compose.ui.geometry.Size(s * 0.2f, s)) }
                MediaGlyph.Open -> {   // "open in app": a box with an arrow
                    drawRoundRect(c, Offset(0f, s * 0.2f), androidx.compose.ui.geometry.Size(s * 0.8f, s * 0.8f),
                        androidx.compose.ui.geometry.CornerRadius(s * 0.12f), style = Stroke(s * 0.12f))
                    drawLine(c, Offset(s * 0.4f, s * 0.6f), Offset(s, 0f), strokeWidth = s * 0.13f)
                    drawLine(c, Offset(s * 0.55f, 0f), Offset(s, 0f), strokeWidth = s * 0.13f)
                    drawLine(c, Offset(s, 0f), Offset(s, s * 0.45f), strokeWidth = s * 0.13f)
                }
            }
        }
    }
}
