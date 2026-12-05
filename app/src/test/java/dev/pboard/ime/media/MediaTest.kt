package dev.pboard.ime.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTest {
    private fun file(fmt: String, w: Int, h: Int, size: Long) =
        """"$fmt":{"url":"https://static.klipy.com/x/$w$fmt.$fmt","width":$w,"height":$h,"size":$size}"""

    private fun gif(slug: String, type: String = "gif", mdGifSize: Long = 50_000) = """
        {"id":2293600485658304,"slug":"$slug","title":"T $slug","type":"$type","tags":["a"],
         "blur_preview":"data:image/jpeg;base64,AAAA",
         "file":{"md":{${file("gif", 480, 420, mdGifSize)},${file("webp", 480, 420, 20_000)}},
                 "sm":{${file("gif", 220, 193, 9_000)},${file("webp", 220, 193, 4_000)}},
                 "xs":{${file("gif", 103, 90, 3_000)}}}}
    """.trimIndent()

    private fun page(vararg items: String, page: Int = 1, hasNext: Boolean = true) =
        """{"result":true,"data":{"data":[${items.joinToString(",")}],"current_page":$page,"per_page":24,"has_next":$hasNext,"meta":{"item_min_width":80}}}"""

    @Test
    fun jsonRoundTrip() {
        val v = Json.parse("""{"a":[1,2.5,-3e2,true,false,null,"x\"y\\zé\n"],"b":{}}""")
        val m = v.obj()!!
        assertEquals(listOf(1L, 2.5, -300.0, true, false, null, "x\"y\\zé\n"), m["a"])
        val w = mapOf("s" to "q\"\u0001é", "n" to 2.5, "l" to listOf(1L, null, true), "o" to mapOf("k" to "v"))
        assertEquals(w, Json.parse(Json.write(w)))
    }

    @Test(expected = Json.ParseException::class)
    fun jsonRejectsGarbage() { Json.parse("{\"a\":1,}x") }

    @Test
    fun parsesPagesInOrderAndSkipsAds() {
        val p = KlipyParser.page(page(gif("one"), gif("ad1", type = "ad"), gif("two"), page = 3, hasNext = false), MediaKind.GIF)
        assertEquals(listOf("one", "two"), p.items.map { it.slug })
        assertEquals(3, p.page)
        assertFalse(p.hasNext)
        val m = p.items[0]
        assertEquals("2293600485658304", m.id)
        assertEquals("T one", m.title)
        assertEquals("data:image/jpeg;base64,AAAA", m.blur)
        // Preview: small WebP.
        assertEquals("https://static.klipy.com/x/220webp.webp", m.preview!!.url)
        assertEquals(193 / 220f, m.aspect, 1e-4f)
    }

    @Test
    fun stickerKindSkipsGifs() {
        val p = KlipyParser.page(page(gif("g")), MediaKind.STICKER)
        assertTrue(p.items.isEmpty())
    }

    @Test
    fun rejectsNonHttpsUrls() {
        val body = page("""{"id":1,"slug":"x","type":"gif","file":{"sm":{"gif":{"url":"http://evil/x.gif","width":1,"height":1,"size":1}}}}""")
        assertTrue(KlipyParser.page(body, MediaKind.GIF).items.isEmpty())
    }

    @Test
    fun parsesCategoriesAndAutocomplete() {
        val c = KlipyParser.categories("""{"result":true,"data":{"locale":"en_US","categories":[{"category":"thank you","query":"thank you","preview_url":"https://static.klipy.com/a.gif"},{"category":"","query":""}]}}""")
        assertEquals(listOf(MediaCategory("Thank you", "thank you", "https://static.klipy.com/a.gif")), c)
        assertEquals(listOf("help", "hello"), KlipyParser.autocomplete("""{"result":true,"data":["help","","hello"]}"""))
    }

    @Test
    fun sendRenditionFollowsTheField() {
        val m = KlipyParser.page(page(gif("a")), MediaKind.GIF).items[0]
        assertEquals("image/gif" to 480, m.sendRendition(listOf("image/*"))!!.let { it.second to it.first.width })
        assertEquals("image/gif", m.sendRendition(listOf("image/gif", "image/png"))!!.second)
        assertEquals("image/webp", m.sendRendition(listOf("image/webp"))!!.second)
        assertNull(m.sendRendition(listOf("image/png")))
        assertNull(m.sendRendition(emptyList()))
        // Too large at md: falls back to sm.
        val big = KlipyParser.page(page(gif("b", mdGifSize = 9_000_000)), MediaKind.GIF).items[0]
        assertEquals(220, big.sendRendition(listOf("image/gif"))!!.first.width)
    }

    @Test
    fun stickersKeepTransparency() {
        val body = page("""{"id":5,"slug":"s","type":"sticker","file":{"md":{${file("gif", 480, 480, 1000)},${file("webp", 480, 480, 900)},${file("png", 480, 480, 800)}},"sm":{${file("webp", 200, 200, 300)}}}}""")
        val s = KlipyParser.page(body, MediaKind.STICKER).items[0]
        assertEquals("image/webp", s.sendRendition(listOf("image/webp", "image/png"))!!.second)
        assertEquals("image/gif", s.sendRendition(listOf("image/*"))!!.second)
        assertEquals("image/png", s.sendRendition(listOf("image/png"))!!.second)
    }

    @Test
    fun mimeWildcards() {
        assertTrue(MediaItem.mimeMatches("image/*", "image/gif"))
        assertTrue(MediaItem.mimeMatches("*/*", "image/gif"))
        assertFalse(MediaItem.mimeMatches("image/png", "image/gif"))
        assertFalse(MediaItem.mimeMatches("video/*", "image/gif"))
    }

    @Test
    fun masonryUsesTheShortestColumnAndAppends() {
        val cells = Masonry.place(listOf(1f, 0.5f, 0.5f, 1f), columns = 2, colWidth = 100f, gap = 10f)
        assertEquals(listOf(0, 1, 1, 0), cells.map { it.column })
        assertEquals(listOf(0f, 0f, 60f, 110f), cells.map { it.top })
        val more = Masonry.place(listOf(1f, 0.5f, 0.5f, 1f, 0.2f), 2, 100f, 10f, start = cells)
        assertEquals(cells, more.take(4))
        assertEquals(1, more[4].column) // column 1 is filled to 120, column 0 to 220
        assertEquals(210f, Masonry.contentHeight(more))
    }

    @Test
    fun feedPagesDedupeAndDropStaleResponses() {
        val f = MediaFeed("hi")
        val a = KlipyParser.page(page(gif("a"), gif("b")), MediaKind.GIF)
        assertTrue(f.begin())
        assertFalse(f.begin()) // already loading
        assertEquals(2, f.loaded(a))
        assertEquals(2, f.nextPage)
        assertTrue(f.begin())
        val b = KlipyParser.page(page(gif("b"), gif("c"), page = 2, hasNext = false), MediaKind.GIF)
        assertEquals(1, f.loaded(b))
        assertEquals(listOf("a", "b", "c"), f.items.map { it.slug })
        assertFalse(f.begin()) // no next page

        val g = MediaFeed(null)
        assertTrue(g.begin())
        val gen = g.generation
        g.reset()
        assertEquals(0, g.loaded(a, gen)) // response for the old request
        assertTrue(g.isEmpty)
        assertTrue(g.begin())
        g.failed(offline = true)
        assertEquals(MediaFeed.State.OFFLINE, g.state)
        g.retry()
        assertEquals(MediaFeed.State.IDLE, g.state)
        assertTrue(g.begin())
        assertEquals(0, g.loaded(MediaPage(emptyList(), 1, hasNext = true)))
        assertTrue(g.isExhaustedEmpty) // an empty page ends the list
    }

    @Test
    fun recentsRoundTripNewestFirst() {
        val items = KlipyParser.page(page(gif("a"), gif("b")), MediaKind.GIF).items
        var r = emptyList<MediaItem>()
        r = MediaRecents.push(r, items[0])
        r = MediaRecents.push(r, items[1])
        r = MediaRecents.push(r, items[0])
        assertEquals(listOf("a", "b"), r.map { it.slug })
        val back = MediaRecents.decode(MediaRecents.encode(r), MediaKind.GIF)
        assertEquals(r.map { it.slug }, back.map { it.slug })
        assertEquals(r[0].preview, back[0].preview)
        assertEquals(r[0].sendRendition(listOf("image/gif")), back[0].sendRendition(listOf("image/gif")))
        assertNotNull(back[0].blur)
        assertTrue(MediaRecents.decode("not json", MediaKind.GIF).isEmpty())
    }
}
