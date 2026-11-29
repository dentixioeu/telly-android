package tv.telly.app

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/** Full-screen live TV. Up/down changes channel, OK shows what's on, Back opens the guide. */
@Composable
fun TvScreen(model: AppModel) {
    var showGuide by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(true) }
    var bannerPing by remember { mutableIntStateOf(0) }
    val p = model.player
    val surface = remember { FocusRequester() }

    LaunchedEffect(p.tuneCount, bannerPing) {
        bannerVisible = true
        delay(6000)
        bannerVisible = false
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    player = p.exo
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    keepScreenOn = true
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        val e = p.entry
        if (e != null) {
            val next = model.engine?.let { eng -> p.channel?.let { eng.nowAndNext(it).second?.item } }
            when (val k = e.kind) {
                is EntryKind.Ident -> ComingUpCard(model, p.channel, k.next ?: next, e.end)
                is EntryKind.OffAir -> ComingUpCard(model, p.channel, next, e.end, offAir = true)
                else -> when {
                    p.endedEarly -> ComingUpCard(model, p.channel, next, e.end)
                    p.failedTitle != null -> ComingUpCard(model, p.channel, next, e.end, problem = "Couldn't play ${p.failedTitle}")
                    p.isLoading -> TuningCard(p.channel)
                }
            }
        }

        AnimatedVisibility(
            visible = bannerVisible && !showGuide && !showSettings && p.channel != null,
            enter = slideInVertically { it / 2 } + fadeIn(),
            exit = slideOutVertically { it / 2 } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            p.channel?.let { Banner(model, it) }
        }

        when {
            showSettings -> SettingsFlow(model, onClose = { showSettings = false })
            showGuide -> GuideScreen(
                model,
                onTune = { ch -> model.tune(ch); showGuide = false },
                onSettings = { showSettings = true }
            )
            else -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .focusRequester(surface)
                        .onKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                            when (ev.key) {
                                Key.DirectionUp, Key.ChannelUp, Key.PageUp -> { model.channelUp(); true }
                                Key.DirectionDown, Key.ChannelDown, Key.PageDown -> { model.channelDown(); true }
                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.DirectionRight, Key.Info -> { bannerPing++; true }
                                Key.Menu, Key.Guide, Key.MediaPlayPause -> { showGuide = true; true }
                                else -> false
                            }
                        }
                        .focusable()
                )
                LaunchedEffect(Unit) {
                    delay(50)
                    runCatching { surface.requestFocus() }
                }
            }
        }
    }

    BackHandler(enabled = !showGuide && !showSettings) { showGuide = true }
    BackHandler(enabled = showGuide && !showSettings) { showGuide = false }
}

@Composable
fun Banner(model: AppModel, channel: TVChannel) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val (cur, next) = model.engine?.nowAndNext(channel, now) ?: (null to null)
    Row(
        Modifier
            .padding(horizontal = 40.dp, vertical = 28.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xE6101016))
            .border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(22.dp))
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.width(110.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt("${channel.number}", size = 42.sp, weight = FontWeight.Black, color = Palette.Accent)
            Txt(channel.name, size = 12.sp, weight = FontWeight.SemiBold)
        }
        Gap(w = 14)
        val item = cur?.item
        if (cur != null && item != null) {
            PlexImage(model, item.art, Modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(10.dp)), 480, 270)
            Gap(w = 16)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LivePill(); Gap(w = 8)
                    Txt(TimeText.range(cur.start, cur.end), size = 12.sp, color = Palette.Secondary)
                }
                Gap(h = 4)
                Txt(item.headline, size = 20.sp, weight = FontWeight.Bold)
                if (item.detail.isNotEmpty()) Txt(item.detail, size = 13.sp, color = Palette.Secondary)
                Gap(h = 6)
                ProgressBar(((now - cur.start).toFloat() / (cur.end - cur.start)), Modifier.fillMaxWidth(0.9f))
            }
        } else {
            Txt("Off air", size = 20.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        if (next != null) {
            Gap(w = 16)
            Column(Modifier.width(180.dp)) {
                Txt("NEXT · ${TimeText.clock(next.start)}", size = 11.sp, weight = FontWeight.Black, color = Palette.Accent)
                Txt(next.item?.headline ?: "Off air", size = 15.sp, weight = FontWeight.SemiBold, maxLines = 2)
                next.item?.detail?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = Palette.Secondary) }
            }
        }
    }
}

@Composable
fun TuningCard(channel: TVChannel?) {
    Column(
        Modifier.fillMaxSize().background(Color(0x8C000000)),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (channel != null) {
            Txt("${channel.number}", size = 72.sp, weight = FontWeight.Black, color = Palette.Accent)
            Txt(channel.name, size = 20.sp, weight = FontWeight.Bold)
            Gap(h = 14)
        }
        CircularProgressIndicator(color = Color.White)
    }
}

@Composable
fun ComingUpCard(model: AppModel, channel: TVChannel?, next: MediaItem?, until: Long, offAir: Boolean = false, problem: String? = null) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        if (next != null) {
            PlexImage(model, next.art, Modifier.fillMaxSize().blur(24.dp), 640, 360)
            Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        }
        Row(Modifier.fillMaxSize().padding(48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (next != null) {
                PlexImage(model, next.art, Modifier.size(400.dp, 225.dp).clip(RoundedCornerShape(18.dp)), 960, 540)
                Gap(w = 36)
            }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Logo(22.sp)
                    if (channel != null) { Gap(w = 10); Txt("${channel.number} · ${channel.name}", size = 14.sp, color = Palette.Secondary) }
                }
                problem?.let { Gap(h = 6); Txt(it, size = 13.sp, color = Palette.Accent) }
                Gap(h = 10)
                Txt(if (offAir) "Off air" else "Coming up", size = 16.sp, weight = FontWeight.Black, color = Palette.Accent)
                if (next != null) {
                    Txt(next.headline, size = 32.sp, weight = FontWeight.Bold, maxLines = 2)
                    if (next.detail.isNotEmpty()) Txt(next.detail, size = 16.sp, color = Palette.Secondary)
                }
                Gap(h = 8)
                val secs = ((until - now) / 1000).coerceAtLeast(0)
                Txt(if (secs >= 60) "Starts in ${secs / 60}m ${secs % 60}s" else "Starts in ${secs}s", size = 16.sp, color = Palette.Secondary)
            }
        }
    }
}
