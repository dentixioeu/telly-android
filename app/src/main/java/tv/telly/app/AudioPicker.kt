package tv.telly.app

/** Which sound track to play: always the main programme audio, never commentary or audio description. */
data class AudioChoice(
    val partId: Long,
    val streamId: Long,
    /** Position of the chosen track among the file's audio tracks (0 = first). */
    val position: Int,
    /** Plex currently has a different track selected (e.g. the commentary) and needs telling. */
    val plexHadOther: Boolean
)

object AudioPicker {
    private val secondaryWords = listOf(
        "commentary", "commentaries", "director", "descriptive", "description", "described",
        "narrated by", "isolated score", "music only", "karaoke"
    )

    fun isSecondary(text: String?): Boolean {
        val t = text?.lowercase() ?: return false
        return t.isNotEmpty() && secondaryWords.any { it in t }
    }

    fun choose(part: PlexPart): AudioChoice? {
        val partId = part.id ?: return null
        val audio = (part.streams ?: emptyList()).filter { it.streamType == 2 && it.id != null }.sortedBy { it.index ?: 0 }
        if (audio.size < 2) return null
        val main = audio.filter { !isSecondary(it.title) && !isSecondary(it.displayTitle) && !isSecondary(it.extendedDisplayTitle) }
        if (main.isEmpty()) return null
        // Keep Plex's own choice (your language setting) unless it's a commentary; then the default; then the first.
        val pick = main.firstOrNull { it.selected == true } ?: main.firstOrNull { it.isDefault == true } ?: main.first()
        val pickId = pick.id ?: return null
        val position = audio.indexOfFirst { it.id == pickId }.coerceAtLeast(0)
        val current = audio.firstOrNull { it.selected == true }
        return AudioChoice(partId, pickId, position, current?.id != pickId)
    }
}

/**
 * Looks up a programme's sound tracks and, if Plex has the commentary selected, switches Plex to the main one.
 * That also fixes it for every other Plex app you use.
 */
suspend fun PlexServer.mainAudio(ratingKey: String): AudioChoice? = try {
    val text = Http.request(url("/library/metadata/$ratingKey", withToken = false), token = token, timeoutMs = 4_000)
    val part = JsonCodec.decodeFromString<PlexResponse<PlexMetadata>>(text).container.metadata
        ?.firstOrNull()?.media?.firstOrNull()?.parts?.firstOrNull()
    val choice = part?.let { AudioPicker.choose(it) }
    if (choice != null && choice.plexHadOther) {
        try {
            Http.request(
                url("/library/parts/${choice.partId}", mapOf("audioStreamID" to "${choice.streamId}", "allParts" to "1"), withToken = false),
                method = "PUT", token = token, timeoutMs = 4_000
            )
        } catch (_: Exception) {
        }
    }
    choice
} catch (e: Exception) {
    null
}
