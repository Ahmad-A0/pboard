package dev.pboard.ime.media

import android.content.Context

/**
 * Recently sent GIFs / stickers: metadata and the provider's URLs only (no media is stored), app-private, newest
 * first. Not recorded in incognito fields. Cleared by Settings › "Reset GIF and sticker history".
 */
object MediaRecents {
    const val MAX = 48
    private const val PREFS = "media_recents"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context, kind: MediaKind): List<MediaItem> =
        decode(prefs(context).getString(kind.path, null).orEmpty(), kind)

    fun add(context: Context, item: MediaItem) {
        val p = prefs(context)
        val now = decode(p.getString(item.kind.path, null).orEmpty(), item.kind)
        p.edit().putString(item.kind.path, encode(push(now, item))).apply()
    }

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    fun push(list: List<MediaItem>, item: MediaItem): List<MediaItem> =
        (listOf(item) + list.filter { it.slug != item.slug }).take(MAX)

    /** Keeps the sizes the panel and sending use (`md`, `sm`, `xs`). */
    fun encode(list: List<MediaItem>): String = Json.write(list.map { m ->
        mapOf(
            "id" to m.id,
            "slug" to m.slug,
            "title" to m.title,
            "blur" to m.blur,
            "file" to m.files.filterKeys { it in setOf("md", "sm", "xs") }.mapValues { (_, f) ->
                f.mapValues { (_, r) -> mapOf("url" to r.url, "width" to r.width, "height" to r.height, "size" to r.bytes) }
            },
        )
    })

    fun decode(s: String, kind: MediaKind): List<MediaItem> {
        if (s.isEmpty()) return emptyList()
        val list = runCatching { Json.parse(s).arr() }.getOrNull() ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val withType = LinkedHashMap(o).apply {
                put("type", if (kind == MediaKind.GIF) "gif" else "sticker")
                put("blur_preview", o["blur"])
            }
            KlipyParser.item(withType, kind)?.copy(id = o.str("id") ?: o.str("slug").orEmpty())
        }
    }
}
