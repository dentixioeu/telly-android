package tv.telly.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

val JsonCodec = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    isLenient = true
}

object PlexIdentity {
    const val PRODUCT = "Telly"
    var clientId: String = "telly-android"
        private set

    fun init(ctx: Context) {
        val prefs = ctx.getSharedPreferences("telly", Context.MODE_PRIVATE)
        clientId = prefs.getString("clientId", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("clientId", it).apply() }
    }

    fun headers(): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "X-Plex-Product" to PRODUCT,
        "X-Plex-Version" to "1.0",
        "X-Plex-Client-Identifier" to clientId,
        "X-Plex-Platform" to "Android",
        "X-Plex-Device" to "Android TV",
        "X-Plex-Device-Name" to "Telly (Android TV)"
    )
}

class PlexHttpException(val code: Int) : Exception("Plex replied with an error ($code)")

object Http {
    suspend fun request(url: String, method: String = "GET", token: String? = null, timeoutMs: Int = 30_000): String =
        withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                PlexIdentity.headers().forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (token != null) c.setRequestProperty("X-Plex-Token", token)
                if (method == "POST") {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(0)
                    c.outputStream.close()
                }
                val code = c.responseCode
                if (code !in 200..299) throw PlexHttpException(code)
                c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
}

// ---------- plex.tv ----------

@Serializable
data class PlexPin(val id: Long, val code: String, val authToken: String? = null)

@Serializable
data class PlexConnection(val uri: String, val local: Boolean = false, val relay: Boolean = false)

@Serializable
data class PlexResource(
    val name: String,
    val clientIdentifier: String,
    val provides: String = "",
    val accessToken: String? = null,
    val owned: Boolean? = null,
    val connections: List<PlexConnection> = emptyList()
)

object PlexTV {
    suspend fun createPin(): PlexPin =
        JsonCodec.decodeFromString(PlexPin.serializer(), Http.request("https://plex.tv/api/v2/pins?strong=false", "POST"))

    suspend fun checkPin(id: Long): PlexPin =
        JsonCodec.decodeFromString(PlexPin.serializer(), Http.request("https://plex.tv/api/v2/pins/$id"))

    suspend fun servers(token: String): List<PlexResource> {
        val text = Http.request("https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", token = token)
        return JsonCodec.decodeFromString<List<PlexResource>>(text).filter { it.provides.contains("server") }
    }

    suspend fun reachable(base: String, token: String?): Boolean = try {
        Http.request(base.trimEnd('/') + "/identity", token = token, timeoutMs = 5_000)
        true
    } catch (e: Exception) {
        false
    }

    /** Tries every address Plex knows at once; keeps the best that answers (local, then remote, then relay). */
    suspend fun bestConnection(r: PlexResource): String? = coroutineScope {
        val ordered = r.connections.sortedBy { rank(it) }
        val checks = ordered.map { c -> async { if (reachable(c.uri, r.accessToken)) c.uri else null } }
        checks.awaitAll().firstOrNull { it != null }
    }

    private fun rank(c: PlexConnection): Int = when {
        c.local && !c.relay -> 0
        !c.relay -> 1
        else -> 2
    }
}

// ---------- Plex Media Server JSON ----------

@Serializable
data class PlexResponse<T>(@SerialName("MediaContainer") val container: PlexContainer<T>)

@Serializable
data class PlexContainer<T>(
    val size: Int? = null,
    val totalSize: Int? = null,
    @SerialName("Metadata") val metadata: List<T>? = null,
    @SerialName("Directory") val directory: List<T>? = null
)

@Serializable
data class PlexSection(val key: String, val title: String, val type: String)

@Serializable
data class PlexTag(val tag: String)

@Serializable
data class PlexPart(
    val id: Long? = null,
    val key: String? = null,
    val file: String? = null,
    val container: String? = null,
    @SerialName("Stream") val streams: List<PlexStream>? = null
)

/** One track inside a file. streamType 1 = video, 2 = audio, 3 = subtitles. */
@Serializable
data class PlexStream(
    val id: Long? = null,
    val streamType: Int? = null,
    val index: Int? = null,
    @SerialName("default") val isDefault: Boolean? = null,
    val selected: Boolean? = null,
    val title: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val languageCode: String? = null
)

@Serializable
data class PlexMedia(
    val container: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    @SerialName("Part") val parts: List<PlexPart>? = null
)

@Serializable
data class PlexMetadata(
    val ratingKey: String? = null,
    val type: String? = null,
    val title: String? = null,
    val summary: String? = null,
    val year: Int? = null,
    val originallyAvailableAt: String? = null,
    val duration: Long? = null,
    val contentRating: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val grandparentTitle: String? = null,
    val grandparentRatingKey: String? = null,
    val grandparentThumb: String? = null,
    val grandparentArt: String? = null,
    @SerialName("Genre") val genres: List<PlexTag>? = null,
    @SerialName("Media") val media: List<PlexMedia>? = null
)

// ---------- A connected server ----------

@Serializable
data class PlexServer(val name: String, val baseUrl: String, val token: String, val machineId: String) {

    fun url(path: String, query: Map<String, String> = emptyMap(), withToken: Boolean = true): String {
        val b = Uri.parse(baseUrl.trimEnd('/') + path).buildUpon()
        query.forEach { (k, v) -> b.appendQueryParameter(k, v) }
        if (withToken) b.appendQueryParameter("X-Plex-Token", token)
        return b.build().toString()
    }

    suspend fun getText(path: String, query: Map<String, String> = emptyMap()): String =
        Http.request(url(path, query, withToken = false), token = token)

    suspend fun sections(): List<PlexSection> {
        val text = getText("/library/sections")
        return JsonCodec.decodeFromString<PlexResponse<PlexSection>>(text).container.directory ?: emptyList()
    }

    /** Fetches every item from a list endpoint, page by page. */
    suspend fun fetchAll(path: String, query: Map<String, String> = emptyMap()): List<PlexMetadata> {
        val all = mutableListOf<PlexMetadata>()
        var start = 0
        val pageSize = 1000
        while (true) {
            val text = getText(path, query + mapOf("X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$pageSize"))
            val page = JsonCodec.decodeFromString<PlexResponse<PlexMetadata>>(text).container
            val items = page.metadata ?: emptyList()
            all += items
            start += items.size
            if (items.isEmpty()) break
            val total = page.totalSize
            if (total != null) {
                if (start >= total) break
            } else if (items.size < pageSize) {
                break
            }
        }
        return all
    }

    fun imageUrl(path: String?, w: Int, h: Int): String? =
        if (path.isNullOrEmpty()) null
        else url("/photo/:/transcode", mapOf("url" to path, "width" to "$w", "height" to "$h", "minSize" to "1", "upscale" to "1"))

    /** The original file. ExoPlayer opens MKV, MP4 and most codecs directly, so this is the normal path. */
    fun directUrl(partKey: String): String = url(partKey)

    /** Plex repackages (or converts the audio of) a file as HLS, starting `offsetSec` in. Used as a fallback. */
    fun streamUrl(ratingKey: String, offsetSec: Long, session: String): String =
        url("/video/:/transcode/universal/start.m3u8", mapOf(
            "path" to "/library/metadata/$ratingKey",
            "mediaIndex" to "0",
            "partIndex" to "0",
            "protocol" to "hls",
            "offset" to "${maxOf(0L, offsetSec)}",
            "fastSeek" to "1",
            "directPlay" to "0",
            "directStream" to "1",
            "directStreamAudio" to "0",
            "videoQuality" to "100",
            "maxVideoBitrate" to "40000",
            "videoResolution" to "3840x2160",
            "subtitles" to "none",
            "location" to "lan",
            "session" to session,
            "X-Plex-Session-Identifier" to session,
            "X-Plex-Client-Identifier" to PlexIdentity.clientId,
            "X-Plex-Product" to PlexIdentity.PRODUCT,
            "X-Plex-Platform" to "Android"
        ))

    suspend fun stopStream(session: String) {
        try {
            Http.request(url("/video/:/transcode/universal/stop", mapOf("session" to session)), token = token, timeoutMs = 5_000)
        } catch (_: Exception) {
        }
    }
}
