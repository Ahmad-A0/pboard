package dev.pboard.ime.emoji

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoticonDataTest {
    @Test
    fun categoriesAreUsable() {
        assertTrue(EmoticonData.categories.size >= 10)
        for (c in EmoticonData.categories) {
            assertTrue(c.title, c.items.size >= 8)
            assertEquals("duplicate in ${c.title}", c.items.size, c.items.toSet().size)
            for (e in c.items) {
                assertFalse(e.isBlank())
                assertFalse('\u0001' in e)
            }
        }
    }

    @Test
    fun everyEmoticonHasASpokenName() {
        assertEquals("Smiling face", EmoticonData.spoken(":-)"))
        assertEquals("Shrug kaomoji", EmoticonData.spoken(EmoticonData.categories.first { it.title == "Shrug" }.items[0]))
        assertEquals("Emoticon", EmoticonData.spoken("not one"))
        for (e in EmoticonData.categories.first { it.title == "Classic" }.items) {
            assertFalse(e, EmoticonData.spoken(e).endsWith("kaomoji"))
        }
    }

    @Test
    fun pushMovesToFrontAndCaps() {
        var l = emptyList<String>()
        for (i in 0 until EmoticonData.MAX_RECENT + 5) l = EmoticonData.push(l, "e$i")
        assertEquals(EmoticonData.MAX_RECENT, l.size)
        assertEquals("e${EmoticonData.MAX_RECENT + 4}", l.first())
        l = EmoticonData.push(l, "e10")
        assertEquals("e10", l.first())
        assertEquals(1, l.count { it == "e10" })
    }

    @Test
    fun encodeRoundTrips() {
        val l = listOf("¯\\_(ツ)_/¯", ":-)", "(╯°□°)╯︵ ┻━┻")
        assertEquals(l, EmoticonData.decode(EmoticonData.encode(l)))
        assertEquals(emptyList<String>(), EmoticonData.decode(""))
    }
}
