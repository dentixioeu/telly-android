package tv.telly.app

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * A British continuity announcer that says what's coming up next, like real telly.
 * Uses the TV's built-in text-to-speech (Google's on most Android TVs), so it's free and works offline.
 */
class Announcer(ctx: Context) {
    private var ready = false
    private var lastKey: String? = null
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) setUp()
    }

    private fun setUp() {
        val result = tts.setLanguage(Locale.UK)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale.ENGLISH)
        // Prefer a good-quality British voice that doesn't need the internet.
        try {
            val best: Voice? = tts.voices
                ?.filter { it.locale.language == "en" && it.locale.country == "GB" && !it.isNetworkConnectionRequired }
                ?.maxByOrNull { it.quality }
            if (best != null) tts.voice = best
        } catch (_: Exception) {
        }
        tts.setSpeechRate(0.95f)
        tts.setPitch(1.0f)
        ready = true
    }

    fun announce(next: MediaItem, channel: TVChannel, startsAt: Long) {
        val key = "${channel.id}|${next.id}|$startsAt"
        if (key == lastKey || !ready) return
        lastKey = key
        tts.speak(line(next, channel), TextToSpeech.QUEUE_FLUSH, Bundle(), key)
    }

    fun stop() {
        if (ready) tts.stop()
    }

    fun reset() { lastKey = null }

    fun shutdown() {
        try { tts.shutdown() } catch (_: Exception) {}
    }

    companion object {
        fun line(item: MediaItem, channel: TVChannel): String {
            val what = when (item.kind) {
                MediaKind.MOVIE -> item.year?.let { "the film ${item.title}, from $it" } ?: "the film ${item.title}"
                MediaKind.EPISODE -> {
                    val show = item.showTitle ?: item.title
                    if (item.title != show && item.title.isNotBlank() && !item.title.lowercase().startsWith("episode"))
                        "$show. Tonight's episode: ${item.title}" else show
                }
            }
            // The same slot always gets the same phrase, so it doesn't change if you flick back.
            val phrases = listOf(
                "Coming up next on ${channel.name}: $what.",
                "Now on ${channel.name}, it's $what.",
                "Stay with us. Next, $what.",
                "You're watching ${channel.name}. Up next, $what."
            )
            val i = ((StableHash.fnv1a(item.id + channel.id) ushr 1) % phrases.size).toInt()
            return phrases[i]
        }
    }
}
