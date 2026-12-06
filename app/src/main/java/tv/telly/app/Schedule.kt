package tv.telly.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil

sealed class EntryKind {
    data class Programme(val item: MediaItem) : EntryKind()
    data class Advert(val item: MediaItem) : EntryKind()
    data class Ident(val next: MediaItem?) : EntryKind()
    data object OffAir : EntryKind()
}

/** Times are epoch milliseconds. */
data class ScheduleEntry(val kind: EntryKind, val start: Long, val end: Long) {
    val item: MediaItem?
        get() = when (kind) {
            is EntryKind.Programme -> kind.item
            is EntryKind.Advert -> kind.item
            else -> null
        }
}

/** A programme as the guide shows it, with its ad break folded in. */
data class GuideSlot(val channelId: String, val item: MediaItem?, val start: Long, val end: Long) {
    val id: String get() = "$channelId|$start"
    fun isLive(t: Long) = t in start until end
}

class AdLibrary(items: List<MediaItem>) {
    val all: List<MediaItem> = items.filter { it.duration in 5.0..240.0 }
    val byDecade: Map<Int, List<MediaItem>> = all.mapNotNull { ad -> decadeOf(ad)?.let { it to ad } }
        .groupBy({ it.first }, { it.second })

    val isEmpty: Boolean get() = all.isEmpty()

    fun pool(decade: Int?): List<MediaItem> {
        if (decade == null || byDecade.isEmpty()) return all
        byDecade[decade]?.let { if (it.isNotEmpty()) return it }
        val nearest = byDecade.keys.minByOrNull { abs(it - decade) }
        return nearest?.let { byDecade[it] } ?: all
    }

    companion object {
        private val fullDecade = Regex("(19|20)\\d0s")
        private val shortDecade = Regex("(?<![0-9])[5-9]0s")
        private val year = Regex("(?<![0-9])(19[5-9]\\d|20[0-2]\\d)(?![0-9])")

        /** "1980s", "80s" or "1984" in the folder or file name, otherwise Plex's year. */
        fun decadeOf(ad: MediaItem): Int? {
            val text = listOfNotNull(ad.filePath, ad.title).joinToString(" ")
            fullDecade.find(text)?.let { return it.value.take(4).toInt() }
            shortDecade.find(text)?.let { return 1900 + it.value.take(2).toInt() }
            year.find(text)?.let { return it.value.toInt() / 10 * 10 }
            return ad.decade
        }
    }
}

/** The programmes a block can play, as an endless repeatable sequence. */
class ContentPool(items: List<MediaItem>, private val order: PlayOrder, private val seed: Long) {
    val items: List<MediaItem> = items.sortedWith(
        compareBy<MediaItem>({ (it.showTitle ?: it.title).lowercase() }, { it.season ?: 0 }, { it.episode ?: 0 }, { it.year ?: 0 }, { it.id })
    )
    val averageDuration: Double = maxOf(60.0, this.items.sumOf { it.duration } / maxOf(1, this.items.size))
    private val groups: List<List<MediaItem>>
    private val permCache = HashMap<Long, IntArray>()

    init {
        groups = if (order == PlayOrder.ROTATE_SHOWS) {
            val byShow = this.items.filter { it.showKey != null }.groupBy { it.showKey!! }
            val movies = this.items.filter { it.showKey == null }
            val g = byShow.keys.sorted().map { byShow.getValue(it) }.toMutableList()
            if (movies.isNotEmpty()) {
                val p = Permutation.make(movies.size, seed xor 0xF11F)
                g += p.map { movies[it] }
            }
            g
        } else emptyList()
    }

    private fun permutation(size: Int, cycle: Int, salt: Long): IntArray {
        val key = cycle.toLong() * 31 + salt
        permCache[key]?.let { if (it.size == size) return it }
        if (permCache.size > 6) permCache.clear()
        val p = Permutation.make(size, seed xor salt xor (cycle.toLong() * -0x61c8864680b583ebL))
        permCache[key] = p
        return p
    }

    fun item(rawIndex: Int): MediaItem {
        val index = maxOf(0, rawIndex)
        return when (order) {
            PlayOrder.IN_ORDER -> items[index % items.size]
            PlayOrder.SHUFFLE -> {
                val n = items.size
                items[permutation(n, index / n, 1)[index % n]]
            }
            PlayOrder.ROTATE_SHOWS -> {
                val g = groups.size
                val round = index / g
                val group = groups[permutation(g, round, 2)[index % g]]
                group[round % group.size]
            }
        }
    }
}

/**
 * Works out what's on every channel at any moment, purely from the clock, so nothing is stored
 * and every TV in the house agrees.
 */
class ScheduleEngine(val channels: List<TVChannel>, library: LibraryIndex, val ads: AdLibrary, adsKey: String?) {
    private val pools = HashMap<String, List<ContentPool?>>()
    private val cache = HashMap<String, List<ScheduleEntry>>()
    private val zone: ZoneId = ZoneId.systemDefault()
    private val reference: LocalDate = LocalDate.of(2024, 1, 1)

    init {
        val programmes = library.items.filter { it.libraryKey != adsKey }
        for (ch in channels) {
            pools[ch.id] = ch.definition.blocks.mapIndexed { i, block ->
                val m = block.filter.matcher(library.collectionMembers(block.filter.collectionKeys))
                val matching = programmes.filter(m)
                if (matching.isEmpty()) null else ContentPool(matching, block.order, ch.definition.seed + i)
            }
        }
    }

    fun programmeCount(channelId: String): Int = pools[channelId]?.sumOf { it?.items?.size ?: 0 } ?: 0

    fun tvDay(t: Long): Int {
        val date = Instant.ofEpochMilli(t - DAY_START_HOUR * HOUR).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(reference, date).toInt()
    }

    fun dayStart(day: Int): Long =
        reference.plusDays(day.toLong()).atTime(DAY_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli()

    private data class Segment(val block: Int, val start: Long, val end: Long)

    private fun segments(blocks: List<ScheduleBlock>): List<Segment> {
        val owner = IntArray(24)
        blocks.forEachIndexed { bi, b ->
            if (bi > 0) for (h in b.clockHours) owner[(h - DAY_START_HOUR + 24) % 24] = bi
        }
        val out = mutableListOf<Segment>()
        var runStart = 0
        for (h in 1..24) {
            if (h == 24 || owner[h] != owner[runStart]) {
                out += Segment(owner[runStart], runStart * HOUR, h * HOUR)
                runStart = h
            }
        }
        return out
    }

    fun entries(channel: TVChannel, day: Int): List<ScheduleEntry> {
        val key = "${channel.id}#$day"
        cache[key]?.let { return it }
        if (cache.size > 400) cache.clear()

        val start = dayStart(day)
        val end = dayStart(day + 1)
        val blockPools = pools[channel.id] ?: emptyList()
        val segs = segments(channel.definition.blocks)
        val useAds = channel.definition.adverts && !ads.isEmpty

        val blockMs = LongArray(blockPools.size)
        for (s in segs) if (s.block < blockMs.size) blockMs[s.block] += s.end - s.start
        val consumed = IntArray(blockPools.size)

        val out = mutableListOf<ScheduleEntry>()
        var t = start

        segs.forEachIndexed { si, seg ->
            val isLast = si == segs.size - 1
            val segEnd = if (isLast) end else start + seg.end
            if (t >= segEnd) return@forEachIndexed
            val pool = blockPools.getOrNull(seg.block)
            if (pool == null) {
                out += ScheduleEntry(EntryKind.OffAir, t, segEnd)
                t = segEnd
                return@forEachIndexed
            }
            val perDay = ceil(blockMs[seg.block] / 1000.0 / pool.averageDuration).toInt()
            val base = day * maxOf(1, perDay)

            while (t < segEnd) {
                var item = pool.item(base + consumed[seg.block])
                if (isLast && t + (item.duration * 1000).toLong() > end) {
                    var found: MediaItem? = null
                    for (step in 1..30) {
                        val c = pool.item(base + consumed[seg.block] + step)
                        if (t + (c.duration * 1000).toLong() <= end) {
                            found = c
                            consumed[seg.block] += step
                            break
                        }
                    }
                    if (found == null) break
                    item = found
                }
                consumed[seg.block] += 1
                val progEnd = t + (item.duration * 1000).toLong()
                out += ScheduleEntry(EntryKind.Programme(item), t, progEnd)
                t = progEnd
                if (t < end) {
                    val next = pool.item(base + consumed[seg.block])
                    t = if (useAds) {
                        appendBreak(out, t, end, item.decade, next, channel.definition.seed)
                    } else {
                        // No adverts: a short "coming up next" moment between programmes, like real telly.
                        val identEnd = minOf(end, t + ANNOUNCER_MS)
                        out += ScheduleEntry(EntryKind.Ident(next), t, identEnd)
                        identEnd
                    }
                }
            }
        }
        if (t < end) out += ScheduleEntry(EntryKind.Ident(null), t, end)
        cache[key] = out
        return out
    }

    /** Adverts from the programme's decade until the next 5-minute mark (at least 90 seconds). */
    private fun appendBreak(out: MutableList<ScheduleEntry>, from: Long, limit: Long, decade: Int?, next: MediaItem?, seed: Long): Long {
        val fiveMin = 5 * 60_000L
        val target = minOf(limit, ((from + 90_000 + fiveMin - 1) / fiveMin) * fiveMin)
        val pool = ads.pool(decade)
        if (pool.isEmpty()) {
            val identEnd = minOf(limit, from + ANNOUNCER_MS)
            out += ScheduleEntry(EntryKind.Ident(next), from, identEnd)
            return identEnd
        }
        val adsEnd = target - ANNOUNCER_MS
        val rng = SplitMix64(seed xor from)
        var t = from
        val used = HashSet<String>()
        var misses = 0
        while (adsEnd - t > 4_000 && misses < 12) {
            val ad = pool[rng.below(pool.size)]
            val len = (ad.duration * 1000).toLong()
            if ((ad.id in used && used.size < pool.size) || t + len > adsEnd) { misses++; continue }
            used += ad.id
            out += ScheduleEntry(EntryKind.Advert(ad), t, t + len)
            t += len
        }
        if (target > t) {
            out += ScheduleEntry(EntryKind.Ident(next), t, target)
            t = target
        }
        return t
    }

    fun entryAt(channel: TVChannel, t: Long): ScheduleEntry? {
        val day = tvDay(t)
        for (d in listOf(day, day - 1, day + 1)) {
            entries(channel, d).firstOrNull { t >= it.start && t < it.end }?.let { return it }
        }
        return null
    }

    private fun entriesBetween(channel: TVChannel, from: Long, to: Long): List<ScheduleEntry> {
        val out = mutableListOf<ScheduleEntry>()
        for (d in tvDay(from)..maxOf(tvDay(from), tvDay(to))) {
            out += entries(channel, d).filter { it.end > from && it.start < to }
        }
        return out
    }

    fun guideSlots(channel: TVChannel, from: Long, to: Long): List<GuideSlot> {
        val raw = entriesBetween(channel, from - 4 * HOUR, to + 3 * HOUR)
        val slots = mutableListOf<GuideSlot>()
        var cur: GuideSlot? = null
        for (e in raw) {
            when (val k = e.kind) {
                is EntryKind.Programme -> { cur?.let { slots += it }; cur = GuideSlot(channel.id, k.item, e.start, e.end) }
                is EntryKind.OffAir -> { cur?.let { slots += it }; cur = GuideSlot(channel.id, null, e.start, e.end) }
                else -> cur = cur?.copy(end = e.end) ?: GuideSlot(channel.id, null, e.start, e.end)
            }
        }
        cur?.let { slots += it }
        return slots.filter { it.end > from && it.start < to }
    }

    fun nowAndNext(channel: TVChannel, t: Long = System.currentTimeMillis()): Pair<GuideSlot?, GuideSlot?> {
        val slots = guideSlots(channel, t, t + 6 * HOUR)
        val i = slots.indexOfFirst { it.isLive(t) }
        if (i < 0) return null to null
        return slots[i] to slots.getOrNull(i + 1)
    }

    companion object {
        const val DAY_START_HOUR = 6
        const val HOUR = 3_600_000L
        /** Kept free at the end of every break for the announcer ("Coming up next…"). */
        const val ANNOUNCER_MS = 12_000L
    }
}
