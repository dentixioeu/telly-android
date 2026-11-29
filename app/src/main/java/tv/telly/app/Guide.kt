package tv.telly.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val WINDOW_MS = 150 * 60_000L
private val CHANNEL_COL = 150.dp
private val GRID_W = 700.dp
private val ROW_H = 50.dp

private fun dpFor(ms: Long): Dp = GRID_W * (ms.toFloat() / WINDOW_MS)

/** The TV guide: a preview of whatever you're on, then channels × time. The channel keeps playing behind. */
@Composable
fun GuideScreen(model: AppModel, onTune: (TVChannel) -> Unit, onSettings: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val windowStart = now / 1_800_000L * 1_800_000L
    val windowEnd = windowStart + WINDOW_MS
    val engine = model.engine
    val current = model.player.channel
    var focused by remember { mutableStateOf<GuideSlot?>(null) }
    val initial = remember { FocusRequester() }

    val rows = remember(model.channels, windowStart, engine) {
        if (engine == null) emptyList() else model.channels.map { it to engine.guideSlots(it, windowStart, windowEnd) }
    }

    LaunchedEffect(Unit) {
        if (current != null && engine != null) focused = engine.nowAndNext(current, now).first
        delay(80)
        runCatching { initial.requestFocus() }
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xF7000000), Color(0xE0000000), Color(0xF2000000))))) {
        Column(Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(26.sp); Gap(w = 12)
                Txt("Guide", size = 18.sp, color = Palette.Secondary, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Txt(TimeText.clock(now), size = 18.sp, weight = FontWeight.SemiBold)
                Gap(w = 16)
                FocusBox(onClick = onSettings, modifier = Modifier.size(width = 96.dp, height = 32.dp), color = Palette.PanelRaised) { f ->
                    Txt("Settings", size = 13.sp, weight = FontWeight.Bold, color = if (f) Color.Black else Color.White, modifier = Modifier.align(Alignment.Center))
                }
            }
            Gap(h = 8)
            Hero(model, focused, now)
            Gap(h = 8)
            // time ruler
            Row {
                Spacer(Modifier.width(CHANNEL_COL))
                Box(Modifier.width(GRID_W).height(20.dp).clipToBounds()) {
                    for (i in 0 until 5) {
                        Txt(TimeText.clock(windowStart + i * 1_800_000L), size = 12.sp, color = Palette.Secondary, modifier = Modifier.offset(x = dpFor(i * 1_800_000L) + 6.dp))
                    }
                    Box(Modifier.offset(x = dpFor(now - windowStart)).width(2.dp).fillMaxHeight().background(Palette.Accent))
                }
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                for ((ch, slots) in rows) {
                    GuideRow(ch, slots, ch.id == current?.id, now, windowStart, windowEnd, initial, onTune) { focused = it }
                }
            }
        }
    }
}

@Composable
private fun GuideRow(
    ch: TVChannel,
    slots: List<GuideSlot>,
    tuned: Boolean,
    now: Long,
    windowStart: Long,
    windowEnd: Long,
    initial: FocusRequester,
    onTune: (TVChannel) -> Unit,
    onFocusSlot: (GuideSlot) -> Unit
) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(CHANNEL_COL), verticalAlignment = Alignment.CenterVertically) {
            Txt("${ch.number}", size = 18.sp, weight = FontWeight.Black, color = if (tuned) Palette.Accent else Color(0xD9FFFFFF), modifier = Modifier.width(36.dp))
            Gap(w = 8)
            Column(Modifier.weight(1f)) {
                Txt(ch.name, size = 13.sp, weight = FontWeight.Bold)
                if (tuned) Txt("Watching", size = 10.sp, weight = FontWeight.Black, color = Palette.Accent)
            }
        }
        Row(Modifier.width(GRID_W).height(ROW_H).clipToBounds()) {
            for (slot in slots) {
                val visStart = maxOf(slot.start, windowStart)
                val visEnd = minOf(slot.end, windowEnd)
                val w = dpFor(visEnd - visStart)
                val live = slot.isLive(now)
                if (w < 14.dp) Spacer(Modifier.width(w)) else FocusBox(
                    onClick = { onTune(ch) },
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .width(w - 4.dp)
                        .height(ROW_H)
                        .then(if (tuned && live) Modifier.focusRequester(initial) else Modifier),
                    color = if (live) Palette.PanelRaised else Palette.Panel,
                    zoom = false,
                    onFocus = { if (it) onFocusSlot(slot) }
                ) { f ->
                    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                        val prefix = if (slot.start < windowStart) "‹ " else ""
                        Txt(prefix + (slot.item?.headline ?: "Off air"), size = 13.sp, weight = FontWeight.SemiBold, color = if (f) Color.Black else Color.White)
                        if (w > 110.dp) {
                            val sub = slot.item?.detail?.takeIf { it.isNotEmpty() } ?: TimeText.range(slot.start, slot.end)
                            Txt(sub, size = 11.sp, color = if (f) Color.DarkGray else Palette.Secondary)
                        }
                    }
                    if (live && !f) {
                        Box(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 5.dp).size(22.dp, 2.dp).clip(RoundedCornerShape(1.dp)).background(Palette.Accent))
                    }
                }
            }
        }
    }
}

@Composable
private fun Hero(model: AppModel, slot: GuideSlot?, now: Long) {
    val ch = slot?.let { s -> model.channels.firstOrNull { it.id == s.channelId } }
    Row(Modifier.fillMaxWidth().height(150.dp)) {
        Column(Modifier.weight(1f)) {
            if (ch != null) Txt("${ch.number} · ${ch.name.uppercase()}", size = 11.sp, weight = FontWeight.Black, color = Palette.Accent)
            Txt(slot?.item?.headline ?: "Off air", size = 28.sp, weight = FontWeight.Bold)
            slot?.item?.detail?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 15.sp, color = Palette.Secondary) }
            if (slot != null) {
                Gap(h = 4)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        slot.isLive(now) -> LivePill()
                        slot.start > now -> {
                            val mins = ((slot.start - now) / 60_000).toInt()
                            Txt(if (mins < 60) "In $mins min" else "Later", size = 11.sp, weight = FontWeight.Black)
                        }
                    }
                    Gap(w = 8)
                    Txt(TimeText.range(slot.start, slot.end), size = 13.sp, color = Palette.Secondary)
                    slot.item?.contentRating?.let { r ->
                        Gap(w = 8)
                        Txt(KidsRules.normalise(r) ?: r, size = 10.sp, weight = FontWeight.Bold, modifier = Modifier.border(1.dp, Color(0x80FFFFFF), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                }
                if (slot.isLive(now)) {
                    Gap(h = 6)
                    ProgressBar((now - slot.start).toFloat() / (slot.end - slot.start), Modifier.width(260.dp), height = 4)
                }
            }
            slot?.item?.summary?.takeIf { it.isNotEmpty() }?.let { Gap(h = 6); Txt(it, size = 12.sp, color = Palette.Secondary, maxLines = 2) }
        }
        Gap(w = 24)
        PlexImage(model, slot?.item?.art, Modifier.size(266.dp, 150.dp).clip(RoundedCornerShape(14.dp)), 640, 360)
    }
}
