package tv.telly.app

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class PlayOrder(val label: String) {
    ROTATE_SHOWS("Mix shows, episodes in order"),
    SHUFFLE("Shuffle everything"),
    IN_ORDER("Play in order")
}

/** What a channel is allowed to play. Empty lists mean "anything". */
@Serializable
data class ContentFilter(
    val kinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.EPISODE),
    val libraryKeys: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val decades: List<Int> = emptyList(),
    val showKeys: List<String> = emptyList(),
    val collectionKeys: List<String> = emptyList(),
    val itemKeys: List<String> = emptyList(),
    val kidsOnly: Boolean = false
) {
    val isHandPicked: Boolean get() = showKeys.isNotEmpty() || collectionKeys.isNotEmpty() || itemKeys.isNotEmpty()

    fun matcher(collectionMembers: Set<String>): (MediaItem) -> Boolean {
        val libs = libraryKeys.toSet()
        val wantedGenres = genres.map { it.lowercase() }.toSet()
        val dec = decades.toSet()
        val shows = showKeys.toSet()
        val picked = itemKeys.toSet()
        val handPicked = isHandPicked
        return { item ->
            when {
                item.kind !in kinds -> false
                libs.isNotEmpty() && item.libraryKey !in libs -> false
                kidsOnly && !item.kidFriendly -> false
                wantedGenres.isNotEmpty() && item.genres.none { it.lowercase() in wantedGenres } -> false
                dec.isNotEmpty() && (item.decade == null || item.decade !in dec) -> false
                handPicked -> {
                    val inShows = item.showKey != null && item.showKey in shows
                    val inCollections = item.id in collectionMembers || (item.showKey != null && item.showKey in collectionMembers)
                    inShows || inCollections || item.id in picked
                }
                else -> true
            }
        }
    }
}

/** A slice of the day. The first block covers every hour that later blocks don't claim. */
@Serializable
data class ScheduleBlock(
    val id: String = UUID.randomUUID().toString(),
    val startHour: Int = 0,
    val endHour: Int = 0,
    val filter: ContentFilter = ContentFilter(),
    val order: PlayOrder = PlayOrder.ROTATE_SHOWS
) {
    val clockHours: List<Int>
        get() {
            if (startHour == endHour) return (0 until 24).toList()
            val hours = mutableListOf<Int>()
            var h = startHour
            while (h != endHour) { hours += h; h = (h + 1) % 24 }
            return hours
        }
}

@Serializable
data class ChannelDefinition(
    val id: String,
    val name: String,
    val isAuto: Boolean = false,
    val blocks: List<ScheduleBlock> = listOf(ScheduleBlock()),
    val adverts: Boolean = true
) {
    val seed: Long get() = StableHash.fnv1a(id)
    val filter: ContentFilter get() = blocks.firstOrNull()?.filter ?: ContentFilter()
    val order: PlayOrder get() = blocks.firstOrNull()?.order ?: PlayOrder.ROTATE_SHOWS

    companion object {
        fun newCustom() = ChannelDefinition(id = "custom.${UUID.randomUUID()}", name = "")
    }
}

data class TVChannel(val definition: ChannelDefinition, val number: Int) {
    val id: String get() = definition.id
    val name: String get() = definition.name
}

@Serializable
data class ChannelConfig(
    val custom: List<ChannelDefinition> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val order: List<String> = emptyList(),
    /** null = find a library called Adverts automatically, "none" = off, otherwise a library key. */
    val advertSource: String? = null,
    val lastChannelId: String? = null,
    /** The "coming up next" voice. */
    val announcer: Boolean = true
)

object AutoChannels {
    private const val MIN_HOURS = 4.0

    fun generate(library: LibraryIndex, adsKey: String?): List<ChannelDefinition> {
        val items = library.items.filter { it.libraryKey != adsKey }
        val result = mutableListOf<ChannelDefinition>()

        fun hours(f: ContentFilter): Double {
            val m = f.matcher(library.collectionMembers(f.collectionKeys))
            return items.filter(m).sumOf { it.duration } / 3600.0
        }

        fun add(id: String, name: String, order: PlayOrder = PlayOrder.ROTATE_SHOWS, minHours: Double = MIN_HOURS, f: ContentFilter) {
            if (hours(f) < minHours) return
            result += ChannelDefinition(id = id, name = name, isAuto = true, blocks = listOf(ScheduleBlock(id = "$id.b0", filter = f, order = order)))
        }

        add("auto.mix", "Telly Mix", f = ContentFilter())
        add("auto.kids", "Kids", f = ContentFilter(kidsOnly = true))
        for (d in library.allDecades.filter { it >= 1950 }) add("auto.decade.$d", decadeName(d), f = ContentFilter(decades = listOf(d)))

        val movies = items.filter { it.kind == MediaKind.MOVIE }
        for (g in topGenres(movies, 8, 10)) add("auto.moviegenre.$g", "$g Films", PlayOrder.SHUFFLE, f = ContentFilter(kinds = setOf(MediaKind.MOVIE), genres = listOf(g)))

        val episodes = items.filter { it.kind == MediaKind.EPISODE }
        for (g in topGenres(episodes, 40, 8)) add("auto.tvgenre.$g", "$g TV", f = ContentFilter(kinds = setOf(MediaKind.EPISODE), genres = listOf(g)))

        library.shows.filter { it.libraryKey != adsKey && it.episodeCount >= 20 }
            .sortedByDescending { it.episodeCount }.take(10)
            .forEach { add("auto.show.${it.id}", it.title, PlayOrder.IN_ORDER, 1.0, ContentFilter(showKeys = listOf(it.id))) }

        library.collections.filter { it.libraryKey != adsKey && it.memberKeys.size >= 3 }
            .forEach { add("auto.collection.${it.id}", it.title, PlayOrder.IN_ORDER, 3.0, ContentFilter(collectionKeys = listOf(it.id))) }

        val libs = library.sections.filter { it.id != adsKey }
        if (libs.size > 1) libs.forEach { add("auto.library.${it.id}", it.title, f = ContentFilter(libraryKeys = listOf(it.id))) }

        return result
    }

    fun decadeName(d: Int): String = if (d >= 2000) "${d}s" else "${d % 100}s"

    private fun topGenres(items: List<MediaItem>, minCount: Int, limit: Int): List<String> =
        items.flatMap { it.genres }.groupingBy { it }.eachCount()
            .filter { it.value >= minCount }.entries.sortedByDescending { it.value }
            .take(limit).map { it.key }.sorted()
}

// ---------- repeatable randomness (same on every TV, every launch) ----------

object StableHash {
    fun fnv1a(s: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (b in s.toByteArray()) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
        return h
    }
}

class SplitMix64(private var state: Long) {
    fun next(): Long {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    fun below(n: Int): Int = if (n <= 0) 0 else ((next() ushr 1) % n).toInt()
}

object Permutation {
    fun make(n: Int, seed: Long): IntArray {
        val a = IntArray(n) { it }
        val rng = SplitMix64(seed)
        for (i in n - 1 downTo 1) {
            val j = rng.below(i + 1)
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
        return a
    }
}
