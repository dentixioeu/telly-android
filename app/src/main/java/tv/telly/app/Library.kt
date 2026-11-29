package tv.telly.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class MediaKind { MOVIE, EPISODE }

/** One playable thing (a film or an episode), flattened for the scheduler. */
@Serializable
data class MediaItem(
    val id: String,
    val kind: MediaKind,
    val title: String,
    val showTitle: String? = null,
    val showKey: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val year: Int? = null,
    val duration: Double,
    val summary: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val genres: List<String> = emptyList(),
    val contentRating: String? = null,
    val libraryKey: String,
    val kidFriendly: Boolean = false,
    val partKey: String? = null,
    val filePath: String? = null
) {
    val decade: Int? get() = year?.let { it / 10 * 10 }

    val headline: String get() = if (kind == MediaKind.EPISODE) (showTitle ?: title) else title

    val detail: String
        get() = when (kind) {
            MediaKind.EPISODE -> listOfNotNull(
                if (season != null && episode != null) "S$season E$episode" else null,
                if (title != showTitle) title else null
            ).joinToString(" · ")
            MediaKind.MOVIE -> year?.toString() ?: "Film"
        }
}

@Serializable
data class LibrarySection(val id: String, val title: String, val type: String)

@Serializable
data class ShowInfo(val id: String, val title: String, val year: Int? = null, val libraryKey: String, val episodeCount: Int)

@Serializable
data class CollectionInfo(val id: String, val title: String, val libraryKey: String, val memberKeys: List<String>)

@Serializable
data class LibraryIndex(
    val sections: List<LibrarySection>,
    val items: List<MediaItem>,
    val shows: List<ShowInfo>,
    val collections: List<CollectionInfo>,
    val fetchedAt: Long
) {
    val allGenres: List<String> get() = items.flatMap { it.genres }.distinct().sorted()
    val allDecades: List<Int> get() = items.mapNotNull { it.decade }.filter { it >= 1920 }.distinct().sorted()

    fun collectionMembers(keys: List<String>): Set<String> {
        if (keys.isEmpty()) return emptySet()
        val wanted = keys.toSet()
        return collections.filter { it.id in wanted }.flatMap { it.memberKeys }.toSet()
    }
}

object KidsRules {
    private val strong = setOf("G", "U", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "UC", "0", "6", "ALL")
    private val mild = setOf("PG", "TV-PG", "7")
    private val adult = setOf("R", "NC-17", "TV-MA", "TV-14", "18", "R18", "15", "12", "12A", "16")
    private val familyGenres = setOf("animation", "children", "kids", "family")

    fun normalise(rating: String?): String? =
        if (rating.isNullOrEmpty()) null else rating.substringAfterLast('/').uppercase()

    fun isKidFriendly(rating: String?, genres: List<String>, libraryTitle: String): Boolean {
        val r = normalise(rating)
        if (r != null && r in adult) return false
        if (r != null && r in strong) return true
        val family = genres.any { it.lowercase() in familyGenres }
        val lib = libraryTitle.lowercase()
        val kidsLibrary = "kid" in lib || "cartoon" in lib || "children" in lib
        return family || kidsLibrary
    }
}

object LibraryLoader {
    suspend fun load(server: PlexServer, progress: suspend (String) -> Unit): LibraryIndex {
        progress("Reading your libraries…")
        val sections = server.sections()
            .filter { it.type == "movie" || it.type == "show" }
            .map { LibrarySection(it.key, it.title, it.type) }

        val items = mutableListOf<MediaItem>()
        val shows = mutableListOf<ShowInfo>()
        val collections = mutableListOf<CollectionInfo>()

        for (section in sections) {
            if (section.type == "movie") {
                progress("Loading films from ${section.title}…")
                server.fetchAll("/library/sections/${section.id}/all", mapOf("type" to "1"))
                    .mapNotNullTo(items) { movieItem(it, section) }
            } else {
                progress("Loading shows from ${section.title}…")
                val showMeta = server.fetchAll("/library/sections/${section.id}/all", mapOf("type" to "2"))
                    .filter { it.ratingKey != null }
                    .associateBy { it.ratingKey!! }
                progress("Loading episodes from ${section.title}…")
                val counts = HashMap<String, Int>()
                for (ep in server.fetchAll("/library/sections/${section.id}/all", mapOf("type" to "4"))) {
                    val item = episodeItem(ep, ep.grandparentRatingKey?.let { showMeta[it] }, section) ?: continue
                    items += item
                    item.showKey?.let { counts[it] = (counts[it] ?: 0) + 1 }
                }
                for ((key, meta) in showMeta) {
                    val count = counts[key] ?: continue
                    shows += ShowInfo(key, meta.title ?: "Show", meta.year, section.id, count)
                }
            }
            try {
                for (col in server.fetchAll("/library/sections/${section.id}/collections")) {
                    val key = col.ratingKey ?: continue
                    val members = try { server.fetchAll("/library/collections/$key/children") } catch (e: Exception) { emptyList() }
                    val memberKeys = members.mapNotNull { it.ratingKey }
                    if (memberKeys.isNotEmpty()) collections += CollectionInfo(key, col.title ?: "Collection", section.id, memberKeys)
                }
            } catch (_: Exception) {
            }
        }
        shows.sortBy { it.title.lowercase() }
        return LibraryIndex(sections, items, shows, collections, System.currentTimeMillis())
    }

    private fun yearOf(m: PlexMetadata): Int? =
        m.originallyAvailableAt?.take(4)?.toIntOrNull() ?: m.year

    private fun movieItem(m: PlexMetadata, section: LibrarySection): MediaItem? {
        val key = m.ratingKey ?: return null
        val ms = m.duration ?: return null
        if (ms < 30_000) return null
        val part = m.media?.firstOrNull()?.parts?.firstOrNull()
        val genres = m.genres?.map { it.tag } ?: emptyList()
        return MediaItem(
            id = key, kind = MediaKind.MOVIE, title = m.title ?: "Untitled",
            year = m.year ?: yearOf(m), duration = ms / 1000.0,
            summary = m.summary, thumb = m.thumb, art = m.art ?: m.thumb,
            genres = genres, contentRating = m.contentRating, libraryKey = section.id,
            kidFriendly = KidsRules.isKidFriendly(m.contentRating, genres, section.title),
            partKey = part?.key, filePath = part?.file
        )
    }

    private fun episodeItem(m: PlexMetadata, show: PlexMetadata?, section: LibrarySection): MediaItem? {
        val key = m.ratingKey ?: return null
        val ms = m.duration ?: return null
        if (ms < 30_000) return null
        val part = m.media?.firstOrNull()?.parts?.firstOrNull()
        val genres = (show?.genres ?: m.genres)?.map { it.tag } ?: emptyList()
        val rating = m.contentRating ?: show?.contentRating
        return MediaItem(
            id = key, kind = MediaKind.EPISODE, title = m.title ?: "Episode",
            showTitle = m.grandparentTitle ?: show?.title, showKey = m.grandparentRatingKey,
            season = m.parentIndex, episode = m.index,
            year = yearOf(m) ?: show?.year, duration = ms / 1000.0,
            summary = m.summary ?: show?.summary,
            thumb = m.grandparentThumb ?: show?.thumb ?: m.thumb,
            art = m.grandparentArt ?: show?.art ?: m.art ?: m.thumb,
            genres = genres, contentRating = rating, libraryKey = section.id,
            kidFriendly = KidsRules.isKidFriendly(rating, genres, section.title),
            partKey = part?.key, filePath = part?.file
        )
    }
}

/** The library is saved on the TV so Telly starts instantly. */
class LibraryCache(private val ctx: Context) {
    private fun file(machineId: String) = File(ctx.filesDir, "library-${machineId.replace(Regex("[^A-Za-z0-9._-]"), "_")}.json")

    suspend fun load(machineId: String): LibraryIndex? = withContext(Dispatchers.IO) {
        try {
            val f = file(machineId)
            if (!f.exists()) null else JsonCodec.decodeFromString(LibraryIndex.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save(index: LibraryIndex, machineId: String) = withContext(Dispatchers.IO) {
        try {
            file(machineId).writeText(JsonCodec.encodeToString(LibraryIndex.serializer(), index))
        } catch (_: Exception) {
        }
    }
}
