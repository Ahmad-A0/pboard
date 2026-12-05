package dev.pboard.ime.media

/** GIF and sticker search (online build): what a result list holds. Pure model, no network. */
enum class MediaKind(val path: String) {
    GIF("gifs"),
    STICKER("stickers"),
}

/** One file of an item at one size: `file.<size>.<format>` in the provider's response. */
data class Rendition(val url: String, val width: Int, val height: Int, val bytes: Long) {
    val aspect: Float get() = if (width > 0 && height > 0) height / width.toFloat() else 1f
}

/**
 * A GIF or sticker. [files] maps size (`hd`, `md`, `sm`, `xs`) to format (`gif`, `webp`, `png`, `jpg`, ...) to the file.
 * [blur] is the provider's tiny inline placeholder (a `data:` URI) shown while the preview loads.
 */
data class MediaItem(
    val id: String,
    val slug: String,
    val title: String,
    val kind: MediaKind,
    val blur: String?,
    val files: Map<String, Map<String, Rendition>>,
) {
    private fun pick(sizes: List<String>, formats: List<String>): Rendition? {
        for (s in sizes) for (f in formats) files[s]?.get(f)?.let { return it }
        return null
    }

    /**
     * What the grid shows: the small animated file (`sm`, about 200 px, else `xs`), WebP first (smaller, full alpha),
     * then GIF; a still as a last resort.
     */
    val preview: Rendition? get() = pick(listOf("sm", "xs", "md"), listOf("webp", "gif", "png", "jpg"))

    /** Aspect ratio (height / width) for the masonry layout; stickers keep the preview's own. */
    val aspect: Float get() = (preview ?: pick(listOf("md", "hd"), listOf("gif", "webp")))?.aspect ?: 1f

    /**
     * The file to send for a field that takes [mimes] (EditorInfo.contentMimeTypes): GIFs as `md` GIF (480 px) unless
     * that is over [maxBytes] (1 MB), then `sm`; a field that names image/webp but not GIF gets WebP. Stickers keep their
     * transparency: WebP where the field names it, else GIF, else PNG (a still). Null if nothing fits.
     */
    fun sendRendition(mimes: List<String>, maxBytes: Long = 1_000_000): Pair<Rendition, String>? {
        fun accepts(m: String) = mimes.any { mimeMatches(it, m) }
        val named = { m: String -> mimes.any { it.equals(m, ignoreCase = true) } }
        val order: List<String> = when (kind) {
            MediaKind.GIF -> when {
                accepts("image/gif") -> listOf("gif", "webp")
                accepts("image/webp") -> listOf("webp")
                else -> listOf("gif")
            }
            MediaKind.STICKER -> when {
                named("image/webp") -> listOf("webp", "gif", "png")
                accepts("image/gif") -> listOf("gif", "webp", "png")
                accepts("image/webp") -> listOf("webp", "png")
                else -> listOf("png")
            }
        }.filter { accepts(mimeOf(it)) }
        for (f in order) {
            for (s in listOf("md", "sm", "xs")) {
                val r = files[s]?.get(f) ?: continue
                if (r.bytes in 1..maxBytes || (r.bytes <= 0 && s != "md")) return r to mimeOf(f)
            }
        }
        return null
    }

    companion object {
        fun mimeOf(format: String) = when (format) {
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "png" -> "image/png"
            "jpg" -> "image/jpeg"
            else -> "application/octet-stream"
        }

        /** ClipDescription.compareMimeTypes semantics (`image/ *` and `* / *` wildcards). */
        fun mimeMatches(pattern: String, mime: String): Boolean {
            val p = pattern.lowercase()
            val m = mime.lowercase()
            if (p == "*/*" || p == m) return true
            val slash = p.indexOf('/')
            return slash > 0 && p.endsWith("/*") && m.startsWith(p.substring(0, slash + 1))
        }
    }
}

/** One page of results. [page] is 1-based. */
data class MediaPage(val items: List<MediaItem>, val page: Int, val hasNext: Boolean)

/** A browse category: [title] on the tab, [query] to search for it. */
data class MediaCategory(val title: String, val query: String, val previewUrl: String?)

/** Parses the KLIPY v1 JSON responses. Ads and unknown item types are skipped; the order is kept. */
object KlipyParser {
    fun page(body: String, kind: MediaKind): MediaPage {
        val root = Json.parse(body).obj() ?: throw Json.ParseException("not an object")
        val data = root["data"].obj() ?: throw Json.ParseException("no data")
        val list = data["data"].arr().orEmpty()
        val items = list.mapNotNull { item(it.obj(), kind) }
        val page = data.num("current_page")?.toInt() ?: 1
        val hasNext = data.bool("has_next") ?: false
        return MediaPage(items, page, hasNext)
    }

    /** One result; null for ads (type "ad") and anything without a usable preview. */
    fun item(o: Map<String, Any?>?, kind: MediaKind): MediaItem? {
        if (o == null) return null
        val type = o.str("type")
        val expected = if (kind == MediaKind.GIF) "gif" else "sticker"
        if (type != null && type != expected) return null
        val slug = o.str("slug") ?: return null
        val file = o["file"].obj() ?: return null
        val files = LinkedHashMap<String, Map<String, Rendition>>()
        for ((size, v) in file) {
            val formats = LinkedHashMap<String, Rendition>()
            for ((fmt, r) in v.obj() ?: continue) {
                val ro = r.obj() ?: continue
                val url = ro.str("url") ?: continue
                if (!url.startsWith("https://")) continue
                formats[fmt] = Rendition(url, ro.num("width")?.toInt() ?: 0, ro.num("height")?.toInt() ?: 0, ro.num("size") ?: 0)
            }
            if (formats.isNotEmpty()) files[size] = formats
        }
        val id = o["id"]?.let { if (it is Double) it.toLong().toString() else it.toString() } ?: slug
        val m = MediaItem(id, slug, o.str("title").orEmpty(), kind, o.str("blur_preview")?.takeIf { it.startsWith("data:image/") }, files)
        return m.takeIf { it.preview != null }
    }

    fun categories(body: String): List<MediaCategory> {
        val root = Json.parse(body).obj() ?: return emptyList()
        val list = root["data"].obj()?.get("categories").arr().orEmpty()
        return list.mapNotNull { c ->
            val o = c.obj() ?: return@mapNotNull null
            val q = o.str("query")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = o.str("category")?.takeIf { it.isNotBlank() } ?: q
            MediaCategory(title.replaceFirstChar { it.titlecase() }, q, o.str("preview_url"))
        }
    }

    fun autocomplete(body: String): List<String> {
        val root = Json.parse(body).obj() ?: return emptyList()
        return root["data"].arr().orEmpty().mapNotNull { (it as? String)?.takeIf { s -> s.isNotBlank() } }
    }
}
