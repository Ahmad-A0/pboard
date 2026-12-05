package dev.pboard.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PackIndexTest {
    private val sha = "261aee9135250efa42211830595653b8fe6966b08fe7a9ba265d75e3983f7b3c"

    private fun entry(name: String, pkg: String, file: String, extra: String = "", sha256: String = sha) = """
        {"name": "$name", "package": "$pkg", "versionCode": 2, "file": "$file", "sizeBytes": 182572757,
         "sha256": "$sha256", "signerSha256": "1c05", "about": "x" $extra}
    """

    @Test fun parsesTheIndexWrittenByPacksSh() {
        val idx = PackIndex.parse("""{"packs": [${entry("voice-en", "dev.pboard.pack.voice.en", "pboard-voice-en-v2.apk", ""","abis": ["arm64-v8a"]""")},
            ${entry("translate-de", "dev.pboard.pack.translate.de", "pboard-translate-de-v2.apk")}]}""")
        assertEquals(2, idx.packs.size)
        val v = idx.byPackage("dev.pboard.pack.voice.en")!!
        assertEquals(2L, v.versionCode)
        assertEquals(182572757L, v.sizeBytes)
        assertEquals(listOf("arm64-v8a"), v.abis)
        assertTrue(v.supports(listOf("arm64-v8a", "armeabi-v7a")))
        assertFalse(v.supports(listOf("x86_64")))
        // data-only packs (no abis) fit every device
        assertTrue(idx.byPackage("dev.pboard.pack.translate.de")!!.supports(listOf("x86_64")))
        assertNull(idx.byPackage("dev.pboard.pack.scan"))
    }

    @Test fun skipsUnsafeOrForeignEntries() {
        val idx = PackIndex.parse("""{"format": 1, "packs": [
            ${entry("a", "com.evil.app", "a.apk")},
            ${entry("b", "dev.pboard.pack.scan", "../../escape.apk")},
            ${entry("c", "dev.pboard.pack.scan", "sub/dir.apk")},
            ${entry("d", "dev.pboard.pack.scan", "scan.apk", sha256 = "abc")},
            ${entry("e", "dev.pboard.pack.scan", "scan.zip")},
            {"name": "f", "package": "dev.pboard.pack.scan"},
            ${entry("ok", "dev.pboard.pack.scan", "pboard-scan-v2.apk", ""","future": {"x": [1, 2]}""")}
        ]}""")
        assertEquals(listOf("ok"), idx.packs.map { it.name })
    }

    @Test fun rejectsNewerFormatsAndGarbage() {
        for (bad in listOf("""{"format": 2, "packs": []}""", "[]", "{", """{"packs": 3}""", "<html>Not found</html>")) {
            try {
                PackIndex.parse(bad)
                fail("accepted $bad")
            } catch (e: Exception) {
                // expected
            }
        }
    }

    @Test fun checksumsAreCaseInsensitive() {
        val idx = PackIndex.parse("""{"packs": [${entry("scan", "dev.pboard.pack.scan", "s.apk", sha256 = sha.uppercase())}]}""")
        assertEquals(sha, idx.packs.single().sha256)
    }
}
