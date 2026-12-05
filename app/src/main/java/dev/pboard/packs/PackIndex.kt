package dev.pboard.packs

import dev.pboard.translate.pack.Json

/**
 * One downloadable pack as listed in the pack index (`index.json` next to the pack APKs; written by
 * tools/release/packs.sh). The APK is the same file users can install by hand; the online build downloads it, checks
 * [sha256] and the signing certificate, and keeps it in app storage (see [PackStore]).
 */
data class PackInfo(
    /** Short id, e.g. `voice-en`, `scan`, `translate-de`. */
    val name: String,
    /** Package name inside the APK, e.g. `dev.pboard.pack.voice.en`. */
    val pkg: String,
    val versionCode: Long,
    /** File name of the APK, relative to the index URL. */
    val file: String,
    val sizeBytes: Long,
    /** Lower-case hex SHA-256 of the APK file. */
    val sha256: String,
    /** Informational only: the real check compares with the running app's own signing certificate. */
    val signerSha256: String = "",
    val about: String = "",
    /** ABIs the pack has native code for; empty = no native code (any device). */
    val abis: List<String> = emptyList(),
    /** Oldest pboard versionCode that can use this pack (0 = any). */
    val minAppVersion: Long = 0,
) {
    /** Whether this device can use the pack: native code for one of [deviceAbis], and a new enough app. */
    fun supports(deviceAbis: List<String>): Boolean = abis.isEmpty() || deviceAbis.any { it in abis }
}

/** The pack index: format 1 is `{"format": 1, "packs": [ {...}, ... ]}` (a missing `format` means 1). */
data class PackIndex(val packs: List<PackInfo>) {
    fun byPackage(pkg: String): PackInfo? = packs.firstOrNull { it.pkg == pkg }

    companion object {
        const val FORMAT = 1
        private val PKG = Regex("""dev\.pboard\.pack\.[a-z0-9_.]+""")
        private val FILE = Regex("""[A-Za-z0-9._-]+\.apk""")
        private val SHA = Regex("""[0-9a-f]{64}""")

        /**
         * Parses an index. Entries that are malformed, not pboard packs, or carry an unsafe file name are skipped, so
         * an index written by a newer release still works; an index of a newer *format* is rejected as a whole.
         */
        fun parse(text: String): PackIndex {
            val root = Json.parse(text) as? Map<*, *> ?: throw IllegalArgumentException("index is not an object")
            val format = (root["format"] as? Double)?.toInt() ?: FORMAT
            if (format > FORMAT) throw IllegalArgumentException("index format $format is newer than this app")
            val list = root["packs"] as? List<*> ?: throw IllegalArgumentException("index has no packs")
            val packs = list.mapNotNull { e -> (e as? Map<*, *>)?.let(::entry) }
            return PackIndex(packs.distinctBy { it.pkg })
        }

        private fun entry(m: Map<*, *>): PackInfo? {
            val name = m["name"] as? String ?: return null
            val pkg = m["package"] as? String ?: return null
            val file = m["file"] as? String ?: return null
            val sha = (m["sha256"] as? String)?.lowercase() ?: return null
            val version = (m["versionCode"] as? Double)?.toLong() ?: return null
            val size = (m["sizeBytes"] as? Double)?.toLong() ?: return null
            if (!PKG.matches(pkg) || !FILE.matches(file) || ".." in file || !SHA.matches(sha) || version <= 0 || size <= 0) return null
            return PackInfo(
                name = name, pkg = pkg, versionCode = version, file = file, sizeBytes = size, sha256 = sha,
                signerSha256 = (m["signerSha256"] as? String).orEmpty(),
                about = (m["about"] as? String).orEmpty(),
                abis = (m["abis"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
                minAppVersion = (m["minAppVersion"] as? Double)?.toLong() ?: 0,
            )
        }
    }
}
