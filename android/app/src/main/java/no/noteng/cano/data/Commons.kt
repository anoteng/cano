package no.noteng.cano.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/** A Wikimedia Commons image with what its licence requires us to show. */
data class CommonsImage(
    val thumbUrl: String,
    val pageUrl: String,
    val author: String?,
    val license: String?,
)

/** Looks up Commons files named by an AI (FORMAT.md: item images). */
object Commons {
    const val USER_AGENT = "CanoTravel/0.1 (https://cano.noteng.no)"
    private val cache = mutableMapOf<String, CommonsImage?>()
    private val json = Json { ignoreUnknownKeys = true }

    /** "File:Name.jpg" from a Commons file page or an upload.wikimedia.org URL, else null. */
    fun fileTitle(url: String): String? {
        val u = url.trim()
        val name = when {
            "commons.wikimedia.org/wiki/" in u -> u.substringAfter("/wiki/").substringBefore('?').substringBefore('#')
            "upload.wikimedia.org" in u -> {
                val parts = u.substringBefore('?').split('/')
                // .../commons/thumb/a/ab/Name.jpg/800px-Name.jpg -> Name.jpg
                if ("thumb" in parts) parts.getOrNull(parts.indexOf("thumb") + 3) else parts.lastOrNull()
            }
            else -> null
        } ?: return null
        val decoded = URLDecoder.decode(name, "UTF-8").replace('_', ' ')
        val title = if (decoded.startsWith("File:", ignoreCase = true)) "File:" + decoded.substring(5) else "File:$decoded"
        return title.takeIf { it.length > 5 }
    }

    suspend fun lookup(url: String, width: Int = 1280): CommonsImage? {
        val title = fileTitle(url) ?: return null
        synchronized(cache) { if (title in cache) return cache[title] }
        val result = runCatching { fetch(title, width) }.getOrNull()
        synchronized(cache) { cache[title] = result }
        return result
    }

    private suspend fun fetch(title: String, width: Int): CommonsImage? = withContext(Dispatchers.IO) {
        val q = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2" +
            "&prop=imageinfo&iiprop=url%7Cextmetadata&iiextmetadatafilter=Artist%7CLicenseShortName" +
            "&iiurlwidth=$width&titles=" + URLEncoder.encode(title, "UTF-8")
        val conn = URL(q).openConnection() as HttpURLConnection
        val text = try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode != 200) return@withContext null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val page = json.parseToJsonElement(text).jsonObject["query"]?.jsonObject
            ?.get("pages")?.jsonArray?.firstOrNull()?.jsonObject ?: return@withContext null
        val info = page["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@withContext null
        val meta = info["extmetadata"] as? JsonObject
        fun metaValue(key: String) = meta?.get(key)?.jsonObject?.get("value")?.jsonPrimitive?.content
            ?.let(::stripHtml)?.takeIf { it.isNotBlank() }
        CommonsImage(
            thumbUrl = (info["thumburl"] ?: info["url"])?.jsonPrimitive?.content ?: return@withContext null,
            pageUrl = info["descriptionurl"]?.jsonPrimitive?.content ?: "https://commons.wikimedia.org/wiki/$title",
            author = metaValue("Artist"),
            license = metaValue("LicenseShortName"),
        )
    }

    fun stripHtml(s: String): String =
        s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace(Regex("\\s+"), " ").trim()
}
