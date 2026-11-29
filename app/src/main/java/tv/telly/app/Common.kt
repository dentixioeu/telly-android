package tv.telly.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Palette {
    val Accent = Color(0xFFFF9A2E)
    val AccentDeep = Color(0xFFED4C33)
    val Background = Color(0xFF09090D)
    val Panel = Color(0x12FFFFFF)
    val PanelRaised = Color(0x22FFFFFF)
    val Secondary = Color(0xAAFFFFFF)
    val AccentBrush = Brush.linearGradient(listOf(Accent, AccentDeep))
}

@Composable
fun Txt(
    text: String,
    size: TextUnit = 14.sp,
    color: Color = Color.White,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    modifier: Modifier = Modifier
) {
    Text(text, modifier = modifier, color = color, fontSize = size, fontWeight = weight, maxLines = maxLines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.2f)
}

@Composable
fun Logo(size: TextUnit = 28.sp) {
    Row(verticalAlignment = Alignment.Bottom) {
        Txt("telly", size = size, weight = FontWeight.Black)
        Box(
            Modifier
                .padding(start = 3.dp, bottom = (size.value * 0.18f).dp)
                .size((size.value * 0.22f).dp)
                .clip(CircleShape)
                .background(Palette.AccentBrush)
        )
    }
}

/** A D-pad focusable, clickable box that draws its own focus highlight. */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
    color: Color = Palette.Panel,
    focusedColor: Color = Color.White,
    zoom: Boolean = true,
    onFocus: (Boolean) -> Unit = {},
    content: @Composable BoxScope.(focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) }
            .scale(if (focused && zoom) 1.03f else 1f)
            .clip(shape)
            .background(if (focused) focusedColor else color)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    ) { content(focused) }
}

/** A row in a settings list: title on the left, value on the right. */
@Composable
fun SettingRow(
    title: String,
    value: String? = null,
    highlight: Boolean = false,
    destructive: Boolean = false,
    chevron: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    FocusBox(onClick = onClick, modifier = modifier.fillMaxWidth().height(44.dp), zoom = false) { f ->
        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(title, size = 15.sp, weight = FontWeight.Medium, color = when {
                f -> Color.Black
                destructive -> Color(0xFFFF6B6B)
                else -> Color.White
            }, modifier = Modifier.weight(1f))
            if (value != null) Txt(value, size = 14.sp, color = if (f) Color.DarkGray else if (highlight) Palette.Accent else Palette.Secondary)
            if (chevron) Txt("  ›", size = 18.sp, color = if (f) Color.DarkGray else Palette.Secondary)
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Txt(text.uppercase(), size = 11.sp, weight = FontWeight.Bold, color = Palette.Accent, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp))
}

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Int = 5) {
    Box(modifier.height(height.dp).clip(CircleShape).background(Color(0x2EFFFFFF))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(Palette.AccentBrush))
    }
}

@Composable
fun LivePill() {
    Box(Modifier.clip(CircleShape).background(Palette.AccentBrush).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Txt("LIVE", size = 10.sp, weight = FontWeight.Black)
    }
}

@Composable
fun PlexImage(model: AppModel, path: String?, modifier: Modifier = Modifier, w: Int = 960, h: Int = 540) {
    val url = model.server?.imageUrl(path, w, h)
    Box(modifier.background(Brush.verticalGradient(listOf(Color(0x14FFFFFF), Color(0x08FFFFFF))))) {
        if (url != null) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSizeCompat())
    }
}

/** Fills the parent Box. */
fun Modifier.matchParentSizeCompat(): Modifier = this.then(Modifier.fillMaxWidth().fillMaxHeight())

@Composable
fun Gap(w: Int = 0, h: Int = 0) = Spacer(Modifier.width(w.dp).height(h.dp))

@Composable
fun Outline(modifier: Modifier = Modifier) = Box(modifier.border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(14.dp)))

object TimeText {
    private val short = SimpleDateFormat("h:mm", Locale.UK)
    private val ampm = SimpleDateFormat("h:mma", Locale.UK)
    fun clock(t: Long): String = ampm.format(Date(t)).lowercase()
    fun range(a: Long, b: Long): String = "${short.format(Date(a))} – ${clock(b)}"
}
