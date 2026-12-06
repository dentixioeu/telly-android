package tv.telly.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private sealed class Route {
    data object Lineup : Route()
    data class Channel(val id: String) : Route()
    data object Editor : Route()
    data class Pick(val kind: String) : Route()
    data object Adverts : Route()
}

/** Settings keeps its own list of screens so Back always goes back exactly one step. */
@Composable
fun SettingsFlow(model: AppModel, onClose: () -> Unit) {
    var stack by remember { mutableStateOf(listOf<Route>()) }
    var draft by remember { mutableStateOf(ChannelDefinition.newCustom()) }
    var draftIsNew by remember { mutableStateOf(true) }

    fun go(r: Route) { stack = stack + r }
    fun back() { if (stack.isEmpty()) onClose() else stack = stack.dropLast(1) }

    BackHandler { back() }

    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        when (val r = stack.lastOrNull()) {
            null -> Page("Settings", key = "home") {
                section("Channels")
                row("Make a new channel") {
                    draft = ChannelDefinition.newCustom(); draftIsNew = true; go(Route.Editor)
                }
                row("Line-up", "${model.channels.size} channels") { go(Route.Lineup) }
                section("Between programmes")
                row("Adverts", if (model.advertItems.isEmpty()) "Off" else "${model.advertItems.size} adverts") { go(Route.Adverts) }
                row("Announcer voice (\u201CComing up next…\u201D)", if (model.config.announcer) "On" else "Off", highlight = model.config.announcer, chevron = false) {
                    model.setAnnouncer(!model.config.announcer)
                }
                section("Library")
                row("Refresh from Plex", if (model.isRefreshing) "Refreshing…" else "Up to date", chevron = false) { model.refreshLibrary(false) }
                section("Server")
                row("Choose another server", model.server?.name, chevron = false) { onClose(); model.changeServer() }
                row("Sign out of Plex", chevron = false, destructive = true) { onClose(); model.signOut() }
            }

            Route.Lineup -> Page("Line-up", "Choose a channel to hide it or move it", key = "lineup") {
                items(model.allDefinitions, key = { it.id }) { def ->
                    val hidden = def.id in model.config.hidden
                    val num = model.numberOf(def.id)?.toString() ?: "–"
                    SettingRow("$num   ${def.name}", if (hidden) "Hidden" else if (!def.isAuto) "Yours" else null, highlight = !def.isAuto && !hidden) {
                        go(Route.Channel(def.id))
                    }
                    Gap(h = 6)
                }
            }

            is Route.Channel -> {
                val def = model.allDefinitions.firstOrNull { it.id == r.id }
                if (def == null) Page("Channel not found", key = "missing") {} else
                    Page(def.name, describe(model, def.filter), key = "ch-${def.id}") {
                        val hidden = def.id in model.config.hidden
                        row("Show in guide", if (hidden) "Off" else "On", highlight = !hidden, chevron = false) { model.setHidden(def.id, !hidden) }
                        row("Move up", chevron = false) { model.move(def.id, -1) }
                        row("Move down", chevron = false) { model.move(def.id, 1) }
                        row("Move to the top", chevron = false) { model.move(def.id, -10_000) }
                        if (!def.isAuto) {
                            section("Your channel")
                            row("Change what's on") { draft = def; draftIsNew = false; go(Route.Editor) }
                            row("Delete channel", chevron = false, destructive = true) { model.deleteCustom(def.id); back() }
                        }
                    }
            }

            Route.Editor -> Editor(model, draft, draftIsNew, onChange = { draft = it }, onPick = { go(Route.Pick(it)) }) {
                model.saveCustom(it)
                stack = listOf(Route.Lineup)
            }

            is Route.Pick -> {
                val lib = model.library
                val adsKey = model.advertLibraryKey
                val f = draft.filter
                fun update(nf: ContentFilter) {
                    val first = draft.blocks.firstOrNull() ?: ScheduleBlock()
                    draft = draft.copy(blocks = listOf(first.copy(filter = nf)))
                }
                when (r.kind) {
                    "shows" -> PickList("TV shows",
                        (lib?.shows ?: emptyList()).filter { it.libraryKey != adsKey }.map { Option(it.id, it.title, "${it.episodeCount} episodes" + (it.year?.let { y -> " · $y" } ?: "")) },
                        f.showKeys, { update(f.copy(showKeys = it)) }, ::back)
                    "films" -> PickList("Films",
                        (lib?.items ?: emptyList()).filter { it.kind == MediaKind.MOVIE && it.libraryKey != adsKey }.sortedBy { it.title.lowercase() }.map { Option(it.id, it.title, it.year?.toString()) },
                        f.itemKeys, { update(f.copy(itemKeys = it)) }, ::back)
                    else -> PickList("Plex collections",
                        (lib?.collections ?: emptyList()).map { Option(it.id, it.title, "${it.memberKeys.size} items") },
                        f.collectionKeys, { update(f.copy(collectionKeys = it)) }, ::back)
                }
            }

            Route.Adverts -> Page("Adverts", "Telly plays adverts from the same decade as the programme", key = "ads") {
                section("Where are your adverts?")
                fun choice(title: String, value: String?) = row(title, if (model.config.advertSource == value) "✓ Chosen" else null, highlight = true, chevron = false) { model.setAdvertSource(value) }
                choice("Find automatically (a library called Adverts)", null)
                choice("Off", "none")
                (model.library?.sections ?: emptyList()).forEach { choice(it.title, it.id) }
                section("Found")
                val counts = model.advertItems.groupingBy { AdLibrary.decadeOf(it) }.eachCount()
                if (counts.isEmpty()) item { Txt("No adverts found yet.", color = Palette.Secondary) }
                counts.entries.sortedBy { it.key ?: 9999 }.forEach { (d, n) ->
                    item { Txt("${d?.let { AutoChannels.decadeName(it) } ?: "No decade found"}:  $n", size = 15.sp, modifier = Modifier.padding(4.dp)) }
                }
                item {
                    Gap(h = 10)
                    Txt("Make a Plex library just for adverts (Other Videos), with a folder for each decade like 1970s, 1980s, 1990s.", size = 13.sp, color = Palette.Secondary, maxLines = 3)
                }
            }
        }
    }
}

private fun describe(model: AppModel, f: ContentFilter): String {
    val lib = model.library ?: return ""
    val parts = mutableListOf<String>()
    if (f.showKeys.isNotEmpty()) {
        val names = lib.shows.filter { it.id in f.showKeys }.map { it.title }
        parts += if (names.size <= 3) names.joinToString(", ") else "${names.size} shows"
    }
    if (f.itemKeys.isNotEmpty()) parts += "${f.itemKeys.size} films"
    if (f.collectionKeys.isNotEmpty()) parts += "${f.collectionKeys.size} collections"
    if (f.kidsOnly) parts += "kids"
    if (f.decades.isNotEmpty()) parts += f.decades.sorted().joinToString(", ") { AutoChannels.decadeName(it) }
    if (f.genres.isNotEmpty()) parts += f.genres.joinToString(", ")
    if (f.kinds == setOf(MediaKind.MOVIE)) parts += "films" else if (f.kinds == setOf(MediaKind.EPISODE)) parts += "TV"
    return if (parts.isEmpty()) "Everything" else parts.joinToString(" · ")
}

// ---------- building blocks ----------

private fun LazyListScope.section(title: String) = item { SectionTitle(title) }

private fun LazyListScope.row(
    title: String,
    value: String? = null,
    highlight: Boolean = false,
    chevron: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit
) = item {
    SettingRow(title, value, highlight = highlight, destructive = destructive, chevron = chevron, onClick = onClick)
    Gap(h = 6)
}

/** A full-screen page with a title and a list. The first row gets focus when the page opens. */
@Composable
private fun Page(title: String, subtitle: String? = null, key: String, content: LazyListScope.() -> Unit) {
    val first = remember(key) { FocusRequester() }
    LaunchedEffect(key) { delay(60); runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 120.dp, vertical = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(title, size = 30.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Logo(20.sp)
        }
        if (subtitle != null) Txt(subtitle, size = 13.sp, color = Palette.Secondary, maxLines = 2)
        Gap(h = 10)
        // The focus target sits on the list itself; the list hands focus to its first row.
        LazyColumn(Modifier.fillMaxWidth().weight(1f).focusRequester(first)) { content() }
    }
}

private data class Option(val id: String, val title: String, val detail: String?)

@Composable
private fun Editor(
    model: AppModel,
    draft: ChannelDefinition,
    isNew: Boolean,
    onChange: (ChannelDefinition) -> Unit,
    onPick: (String) -> Unit,
    onSave: (ChannelDefinition) -> Unit
) {
    val f = draft.filter
    val (count, hours) = model.matchCount(f)
    val nameOk = draft.name.isNotBlank()
    fun label(n: Int, noun: String) = if (n == 0) "None" else "$n $noun${if (n == 1) "" else "s"}"

    Page(if (isNew) "New channel" else "Edit channel", key = "editor") {
        section("Name")
        item {
            OutlinedTextField(
                value = draft.name,
                onValueChange = { onChange(draft.copy(name = it)) },
                singleLine = true,
                placeholder = { Text("Channel name") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Palette.Accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        section("What's on this channel")
        row("TV shows", label(f.showKeys.size, "show"), highlight = f.showKeys.isNotEmpty()) { onPick("shows") }
        row("Films", label(f.itemKeys.size, "film"), highlight = f.itemKeys.isNotEmpty()) { onPick("films") }
        if (model.library?.collections?.isNotEmpty() == true)
            row("Plex collections", label(f.collectionKeys.size, "collection"), highlight = f.collectionKeys.isNotEmpty()) { onPick("collections") }
        item {
            Txt(if (f.isHandPicked) "$count programmes · about $hours hours of telly" else "Pick at least one show or film.", size = 13.sp, color = Palette.Secondary, modifier = Modifier.padding(4.dp))
        }
        section("How it plays")
        row("Play order", draft.order.label, chevron = false) {
            val all = PlayOrder.entries
            val next = all[(all.indexOf(draft.order) + 1) % all.size]
            val first = draft.blocks.firstOrNull() ?: ScheduleBlock()
            onChange(draft.copy(blocks = listOf(first.copy(order = next))))
        }
        row("Adverts between programmes", if (draft.adverts) "On" else "Off", highlight = draft.adverts, chevron = false) {
            onChange(draft.copy(adverts = !draft.adverts))
        }
        item { Gap(h = 10) }
        row(if (isNew) "Create channel" else "Save changes", if (!nameOk) "Name it first" else if (!f.isHandPicked) "Pick something first" else null, highlight = true, chevron = false) {
            if (nameOk && f.isHandPicked) {
                val first = draft.blocks.firstOrNull() ?: ScheduleBlock()
                onSave(draft.copy(name = draft.name.trim(), blocks = listOf(first.copy(startHour = 0, endHour = 0))))
            }
        }
    }
}

@Composable
private fun PickList(title: String, options: List<Option>, selection: List<String>, onSelection: (List<String>) -> Unit, onDone: () -> Unit) {
    var search by remember { mutableStateOf("") }
    val results = if (search.isBlank()) options else options.filter { it.title.contains(search.trim(), ignoreCase = true) }
    val chosen = options.filter { it.id in selection }

    fun toggle(id: String) = onSelection(if (id in selection) selection - id else selection + id)

    Page(title, if (selection.isEmpty()) "Tick as many as you like, then press Back or Done" else "${selection.size} chosen · press Back or Done when finished", key = "pick-$title") {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    placeholder = { Text("Search ${title.lowercase()}") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Palette.Accent),
                    modifier = Modifier.weight(1f)
                )
                Gap(w = 12)
                Box(Modifier.weight(0.4f)) { SettingRow("Done ✓", chevron = false, onClick = onDone) }
            }
            Gap(h = 8)
        }
        if (chosen.isNotEmpty() && search.isBlank()) {
            section("Chosen")
            items(chosen, key = { "c-" + it.id }) { o -> OptionRow(o, true) { toggle(o.id) } }
        }
        section(if (search.isBlank()) "All" else "Results")
        if (results.isEmpty()) item { Txt("Nothing matches “$search”", color = Palette.Secondary) }
        items(results, key = { "a-" + it.id }) { o -> OptionRow(o, o.id in selection) { toggle(o.id) } }
    }
}

@Composable
private fun OptionRow(o: Option, on: Boolean, onClick: () -> Unit) {
    FocusBox(onClick = onClick, modifier = Modifier.fillMaxWidth().height(48.dp).padding(bottom = 6.dp), zoom = false) { f ->
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt(o.title, size = 15.sp, weight = FontWeight.Medium, color = if (f) Color.Black else Color.White)
                o.detail?.let { Txt(it, size = 11.sp, color = if (f) Color.DarkGray else Palette.Secondary) }
            }
            Txt(if (on) "●" else "○", size = 20.sp, color = if (on) Palette.Accent else if (f) Color.DarkGray else Palette.Secondary)
        }
    }
}
