package tv.telly.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Phase {
    data object Launching : Phase()
    data object SignIn : Phase()
    data object PickServer : Phase()
    data class Loading(val message: String) : Phase()
    data object Ready : Phase()
    data class Failed(val message: String) : Phase()
}

class AppModel(ctx: Context, val scope: CoroutineScope) {
    var phase by mutableStateOf<Phase>(Phase.Launching)
    var token by mutableStateOf<String?>(null)
    var server by mutableStateOf<PlexServer?>(null)
    var library by mutableStateOf<LibraryIndex?>(null)
    var config by mutableStateOf(ChannelConfig())
    var autoDefinitions by mutableStateOf(listOf<ChannelDefinition>())
    var channels by mutableStateOf(listOf<TVChannel>())
    var engine by mutableStateOf<ScheduleEngine?>(null)
    var isRefreshing by mutableStateOf(false)

    val player = PlayerController(ctx, scope)
    private val prefs = ctx.getSharedPreferences("telly", Context.MODE_PRIVATE)
    private val cache = LibraryCache(ctx)

    // ---------- start-up ----------

    fun start() = scope.launch {
        token = prefs.getString("token", null)
        server = prefs.getString("server", null)?.let { runCatching { JsonCodec.decodeFromString(PlexServer.serializer(), it) }.getOrNull() }
        prefs.getString("config", null)?.let { s -> runCatching { JsonCodec.decodeFromString(ChannelConfig.serializer(), s) }.getOrNull()?.let { config = it } }

        val s = server
        when {
            token == null -> phase = Phase.SignIn
            s == null -> phase = Phase.PickServer
            else -> {
                val cached = cache.load(s.machineId)
                if (cached != null) {
                    library = cached
                    rebuildChannels()
                    phase = Phase.Ready
                    if (System.currentTimeMillis() - cached.fetchedAt > 6 * 3_600_000L) refreshLibrary(false)
                } else {
                    refreshLibrary(true)
                }
            }
        }
    }

    fun signedIn(newToken: String) {
        token = newToken
        prefs.edit().putString("token", newToken).apply()
        phase = Phase.PickServer
    }

    fun signOut() {
        player.stop()
        token = null; server = null; library = null; channels = emptyList()
        prefs.edit().remove("token").remove("server").apply()
        phase = Phase.SignIn
    }

    fun changeServer() {
        player.stop()
        phase = Phase.PickServer
    }

    suspend fun connect(r: PlexResource): Boolean {
        val url = PlexTV.bestConnection(r) ?: return false
        use(PlexServer(r.name, url, r.accessToken ?: token ?: "", r.clientIdentifier))
        return true
    }

    suspend fun connectManually(address: String): Boolean {
        var text = address.trim()
        if (!text.lowercase().startsWith("http")) text = "http://$text"
        if (!text.substringAfter("://").contains(":")) text += ":32400"
        if (!PlexTV.reachable(text, token)) return false
        val host = android.net.Uri.parse(text).host ?: "Plex"
        use(PlexServer(host, text, token ?: "", host))
        return true
    }

    private suspend fun use(s: PlexServer) {
        server = s
        prefs.edit().putString("server", JsonCodec.encodeToString(PlexServer.serializer(), s)).apply()
        val cached = cache.load(s.machineId)
        if (cached != null) {
            library = cached
            rebuildChannels()
            phase = Phase.Ready
            refreshLibrary(false)
        } else {
            refreshLibrary(true)
        }
    }

    fun refreshLibrary(showProgress: Boolean) {
        val s = server ?: return
        if (isRefreshing) return
        isRefreshing = true
        scope.launch {
            if (showProgress) phase = Phase.Loading("Connecting to ${s.name}…")
            try {
                val index = withContext(Dispatchers.Default) {
                    LibraryLoader.load(s) { msg ->
                        if (showProgress) withContext(Dispatchers.Main) { phase = Phase.Loading(msg) }
                    }
                }
                cache.save(index, s.machineId)
                library = index
                rebuildChannels()
                phase = Phase.Ready
            } catch (e: Exception) {
                if (library == null) phase = Phase.Failed(e.message ?: "Couldn't reach your Plex server.")
            } finally {
                isRefreshing = false
            }
        }
    }

    // ---------- channels ----------

    val advertLibraryKey: String?
        get() {
            val lib = library ?: return null
            val src = config.advertSource
            if (src == "none") return null
            if (src != null && lib.sections.any { it.id == src }) return src
            val words = listOf("advert", "commercial", "ads", "idents")
            return lib.sections.firstOrNull { s -> words.any { s.title.lowercase().contains(it) } }?.id
        }

    val advertItems: List<MediaItem>
        get() {
            val key = advertLibraryKey ?: return emptyList()
            return library?.items?.filter { it.libraryKey == key } ?: emptyList()
        }

    private fun orderDefinitions(defs: List<ChannelDefinition>, order: List<String>): List<ChannelDefinition> {
        val pos = HashMap<String, Int>()
        order.forEachIndexed { i, id -> pos.putIfAbsent(id, i) }
        return defs.withIndex().sortedBy { pos[it.value.id] ?: (10_000 + it.index) }.map { it.value }
    }

    val allDefinitions: List<ChannelDefinition> get() = orderDefinitions(config.custom + autoDefinitions, config.order)

    fun rebuildChannels() {
        val lib = library ?: return
        val cfg = config
        val adsKey = advertLibraryKey
        val ads = advertItems
        scope.launch {
            val built = withContext(Dispatchers.Default) {
                val auto = AutoChannels.generate(lib, adsKey)
                val visible = orderDefinitions(cfg.custom + auto, cfg.order).filter { it.id !in cfg.hidden }
                val chans = visible.mapIndexed { i, d -> TVChannel(d, i + 1) }
                Triple(auto, chans, ScheduleEngine(chans, lib, AdLibrary(ads), adsKey))
            }
            autoDefinitions = built.first
            channels = built.second
            engine = built.third
            server?.let { player.configure(it, built.third) }
            player.announcerEnabled = config.announcer
            val currentId = player.channel?.id ?: config.lastChannelId
            (channels.firstOrNull { it.id == currentId } ?: channels.firstOrNull())?.let { tune(it) }
        }
    }

    fun tune(ch: TVChannel) {
        player.tune(ch)
        if (config.lastChannelId != ch.id) {
            config = config.copy(lastChannelId = ch.id)
            saveConfig()
        }
    }

    fun channelUp() = step(1)
    fun channelDown() = step(-1)

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        val i = channels.indexOfFirst { it.id == player.channel?.id }.coerceAtLeast(0)
        tune(channels[(i + delta + channels.size) % channels.size])
    }

    private fun saveConfig() {
        prefs.edit().putString("config", JsonCodec.encodeToString(ChannelConfig.serializer(), config)).apply()
    }

    private fun change(f: (ChannelConfig) -> ChannelConfig) {
        config = f(config)
        saveConfig()
        rebuildChannels()
    }

    fun saveCustom(def: ChannelDefinition) {
        val currentOrder = allDefinitions.map { it.id }
        change { c ->
            val exists = c.custom.any { it.id == def.id }
            c.copy(
                custom = if (exists) c.custom.map { if (it.id == def.id) def else it } else c.custom + def,
                order = if (exists) c.order else listOf(def.id) + currentOrder,
                hidden = c.hidden - def.id
            )
        }
    }

    fun deleteCustom(id: String) = change { c -> c.copy(custom = c.custom.filter { it.id != id }, order = c.order - id) }

    fun setHidden(id: String, hidden: Boolean) = change { c -> c.copy(hidden = if (hidden) c.hidden + id else c.hidden - id) }

    fun move(id: String, delta: Int) {
        val ids = allDefinitions.map { it.id }.toMutableList()
        val i = ids.indexOf(id)
        if (i < 0) return
        ids.removeAt(i)
        ids.add((i + delta).coerceIn(0, ids.size), id)
        change { it.copy(order = ids) }
    }

    fun setAdvertSource(src: String?) = change { it.copy(advertSource = src) }

    fun setAnnouncer(on: Boolean) {
        config = config.copy(announcer = on)
        player.announcerEnabled = on
        if (!on) player.announcer.stop()
        saveConfig()
    }

    fun matchCount(f: ContentFilter): Pair<Int, Int> {
        val lib = library ?: return 0 to 0
        val adsKey = advertLibraryKey
        val m = f.matcher(lib.collectionMembers(f.collectionKeys))
        val matching = lib.items.filter { it.libraryKey != adsKey && m(it) }
        return matching.size to (matching.sumOf { it.duration } / 3600).toInt()
    }

    fun numberOf(id: String): Int? = channels.firstOrNull { it.id == id }?.number
}
