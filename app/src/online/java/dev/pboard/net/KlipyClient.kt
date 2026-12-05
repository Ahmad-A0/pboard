package dev.pboard.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import android.util.LruCache
import dev.pboard.BuildConfig
import dev.pboard.ime.media.Json
import dev.pboard.ime.media.KlipyParser
import dev.pboard.ime.media.MediaCategory
import dev.pboard.ime.media.MediaItem
import dev.pboard.ime.media.MediaKind
import dev.pboard.ime.media.MediaPage
import dev.pboard.ime.media.MediaSource
import dev.pboard.prefs.PboardPrefs
import dev.pboard.prefs.Prefs
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID

/**
 * GIF / sticker search through KLIPY's REST API (online build only). What leaves the device: the search text or
 * category, the page, the locale, the safe-search level, and a random per-install id ([customerId]; KLIPY uses it for
 * per-user ranking and its recents API; never a device or account id; "Reset GIF and sticker history" replaces it).
 * The share trigger reports which item was sent and for which search. Responses are kept in memory for a few minutes
 * (fewer calls, instant tab switches); nothing is cached on disk. Media comes straight from KLIPY's own URLs.
 */
class KlipyClient private constructor(private val app: Context) : MediaSource {
    private val key = BuildConfig.KLIPY_KEY
    private val base = "https://api.klipy.com/api/v1/"

    private class Cached(val at: Long, val body: String)
    private val cache = LruCache<String, Cached>(96)

    private val customerId: String get() = synchronized(KlipyClient) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getString(KEY_CUSTOMER, null) ?: UUID.randomUUID().toString().also { p.edit().putString(KEY_CUSTOMER, it).apply() }
    }

    private val locale: String get() = Locale.getDefault().let { l ->
        if (l.country.isNullOrEmpty()) l.language else "${l.language}_${l.country}"
    }

    private val contentFilter: String get() = PboardPrefs.get(app)[Prefs.mediaContentFilter].id

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** [path] and [query] never include the key; it is added here and never logged. */
    private fun get(path: String, query: List<Pair<String, String>>, ttlMs: Long): String {
        val q = query.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        val cacheKey = "$path?$q"
        val now = System.currentTimeMillis()
        cache.get(cacheKey)?.let { if (now - it.at < ttlMs) return it.body }
        if (!online()) throw MediaSource.Offline()
        val body = String(request("$base$key/$path?$q", "GET", null, MAX_JSON), Charsets.UTF_8)
        cache.put(cacheKey, Cached(now, body))
        return body
    }

    private fun request(url: String, method: String, json: String?, max: Int): ByteArray {
        val c = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw IOException("connect failed")
        }
        try {
            c.requestMethod = method
            c.connectTimeout = 8000
            c.readTimeout = 12000
            c.instanceFollowRedirects = true
            c.useCaches = false
            c.setRequestProperty("User-Agent", "pboard")
            c.setRequestProperty("Accept", if (json != null || method == "GET" && url.startsWith(base)) "application/json" else "image/*")
            if (json != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            val code = try { c.responseCode } catch (e: UnknownHostException) { throw MediaSource.Offline() }
            if (code !in 200..299) throw IOException("HTTP $code")
            val out = ByteArrayOutputStream()
            c.inputStream.use { inp ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw IOException("too large")
                }
            }
            return out.toByteArray()
        } catch (e: IOException) {
            // Never let a URL (with the app key) reach a log or crash report.
            if (e is MediaSource.Offline) throw e
            throw IOException(e.javaClass.simpleName + (e.message?.takeIf { it.startsWith("HTTP") || it == "too large" }?.let { ": $it" } ?: ""))
        } finally {
            c.disconnect()
        }
    }

    private fun common(page: Int, perPage: Int, kind: MediaKind) = buildList {
        add("page" to page.toString())
        add("per_page" to perPage.coerceIn(8, 50).toString())
        add("customer_id" to customerId)
        add("locale" to locale)
        add("content_filter" to contentFilter)
        // GIFs: only the formats the panel shows or sends (much smaller responses). Stickers keep PNG, which the
        // filter's list does not offer.
        if (kind == MediaKind.GIF) add("format_filter" to "gif,webp")
    }

    override fun trending(kind: MediaKind, page: Int, perPage: Int): MediaPage =
        KlipyParser.page(get("${kind.path}/trending", common(page, perPage, kind), PAGE_TTL), kind)

    override fun search(kind: MediaKind, query: String, page: Int, perPage: Int): MediaPage =
        KlipyParser.page(get("${kind.path}/search", listOf("q" to query.trim()) + common(page, perPage, kind), PAGE_TTL), kind)

    override fun categories(kind: MediaKind): List<MediaCategory> =
        KlipyParser.categories(get("${kind.path}/categories", listOf("locale" to locale), CATEGORY_TTL))

    override fun autocomplete(query: String, limit: Int): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return KlipyParser.autocomplete(get("autocomplete/${enc(q)}", listOf("limit" to limit.toString(), "locale" to locale), CATEGORY_TTL))
    }

    override fun download(url: String, maxBytes: Int): ByteArray {
        // Media only from KLIPY's own hosts, over HTTPS.
        val host = runCatching { URL(url).host }.getOrNull().orEmpty()
        if (!url.startsWith("https://") || !(host == "klipy.com" || host.endsWith(".klipy.com"))) throw IOException("not a KLIPY URL")
        if (!online()) throw MediaSource.Offline()
        return request(url, "GET", null, maxBytes)
    }

    override fun shared(item: MediaItem, query: String?) {
        val body = Json.write(buildMap {
            put("customer_id", customerId)
            if (!query.isNullOrBlank()) put("q", query.trim())
        })
        runCatching { request("$base$key/${item.kind.path}/share/${enc(item.slug)}", "POST", body, MAX_JSON) }
            .onFailure { Log.w(TAG, "share trigger failed: ${it.message}") }
    }

    override fun online(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val TAG = "PboardKlipy"
        private const val PREFS = "klipy"
        private const val KEY_CUSTOMER = "customer_id"
        private const val PAGE_TTL = 5 * 60_000L
        private const val CATEGORY_TTL = 60 * 60_000L
        private const val MAX_JSON = 2 * 1024 * 1024

        @Volatile private var instance: KlipyClient? = null

        fun get(context: Context): KlipyClient =
            instance ?: synchronized(this) { instance ?: KlipyClient(context.applicationContext).also { instance = it } }

        /** Settings › Reset GIF and sticker history: a new random id from now on, and no cached responses. */
        fun reset(context: Context) {
            synchronized(this) {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_CUSTOMER, UUID.randomUUID().toString()).apply()
                instance?.cache?.evictAll()
            }
        }
    }
}
