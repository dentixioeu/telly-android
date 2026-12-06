package tv.telly.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs
import androidx.media3.common.MediaItem as ExoItem

/** Plays whatever the schedule says is on, switching exactly on the schedule's clock. */
class PlayerController(ctx: Context, private val scope: CoroutineScope) {
    val exo: ExoPlayer = ExoPlayer.Builder(ctx).build()

    var channel by mutableStateOf<TVChannel?>(null)
        private set
    var entry by mutableStateOf<ScheduleEntry?>(null)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var endedEarly by mutableStateOf(false)
        private set
    var failedTitle by mutableStateOf<String?>(null)
        private set
    var tuneCount by mutableIntStateOf(0)
        private set

    val announcer = Announcer(ctx)
    var announcerEnabled = true
    private var server: PlexServer? = null
    private var engine: ScheduleEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private val boundary = Runnable { playCurrent() }
    private var streamSession: String? = null
    private var usingStream = false
    private var current: MediaItem? = null
    private var needsSync = false

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        isLoading = false
                        val e = entry
                        if (needsSync && e != null) {
                            needsSync = false
                            val target = System.currentTimeMillis() - e.start
                            if (abs(exo.currentPosition - target) > 2_500) exo.seekTo(target)
                        }
                    }
                    Player.STATE_ENDED -> endedEarly = true
                    else -> {}
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!usingStream) switchToStream() else {
                    isLoading = false
                    failedTitle = current?.headline
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (usingStream) return
                // If the TV can't decode this file's sound or picture (e.g. DTS audio), let Plex convert it.
                for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)) {
                    val groups = tracks.groups.filter { it.type == type }
                    if (groups.isNotEmpty() && groups.none { it.isSupported }) {
                        switchToStream()
                        return
                    }
                }
            }
        })
        exo.playWhenReady = true
    }

    fun configure(server: PlexServer, engine: ScheduleEngine) {
        this.server = server
        this.engine = engine
    }

    fun tune(ch: TVChannel) {
        channel = ch
        tuneCount += 1
        playCurrent()
    }

    fun resume() { channel?.let { tune(it) } }

    fun stop() {
        announcer.stop()
        announcer.reset()
        handler.removeCallbacks(boundary)
        exo.stop()
        exo.clearMediaItems()
        stopStream()
    }

    fun release() {
        stop()
        announcer.shutdown()
        exo.release()
    }

    private fun playCurrent() {
        handler.removeCallbacks(boundary)
        val ch = channel ?: return
        val eng = engine ?: return
        val now = System.currentTimeMillis()
        val e = eng.entryAt(ch, now) ?: return
        entry = e
        endedEarly = false
        failedTitle = null
        val item = when (val k = e.kind) {
            is EntryKind.Programme -> k.item
            is EntryKind.Advert -> k.item
            else -> null
        }
        if (item != null) {
            announcer.stop()
            start(item, now - e.start)
        } else {
            val k = e.kind
            if (k is EntryKind.Ident && k.next != null && announcerEnabled && e.end - now > 4_000) {
                announcer.announce(k.next, ch, e.end)
            } else {
                announcer.stop()
            }
            isLoading = false
            current = null
            exo.stop()
            exo.clearMediaItems()
            stopStream()
        }
        handler.postDelayed(boundary, maxOf(50L, e.end - System.currentTimeMillis()) + 50L)
    }

    private fun start(item: MediaItem, offsetMs: Long) {
        val s = server ?: return
        stopStream()
        current = item
        val part = item.partKey
        if (part == null) {
            playStream(item, offsetMs)
            return
        }
        usingStream = false
        needsSync = true
        isLoading = true
        exo.setMediaItem(ExoItem.fromUri(s.directUrl(part)), maxOf(0L, offsetMs))
        exo.prepare()
        exo.play()
    }

    private fun switchToStream() {
        val item = current ?: return
        val e = entry ?: return
        playStream(item, System.currentTimeMillis() - e.start)
    }

    private fun playStream(item: MediaItem, offsetMs: Long) {
        val s = server ?: return
        stopStream()
        val session = UUID.randomUUID().toString()
        streamSession = session
        usingStream = true
        needsSync = false
        isLoading = true
        val media = ExoItem.Builder()
            .setUri(s.streamUrl(item.id, offsetMs / 1000, session))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()
        exo.setMediaItem(media)
        exo.prepare()
        exo.play()
    }

    private fun stopStream() {
        val session = streamSession ?: return
        val s = server ?: return
        streamSession = null
        scope.launch(Dispatchers.IO) { s.stopStream(session) }
    }
}
