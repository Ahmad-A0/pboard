package dev.pboard.packs

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

/** A pack that could not be stored; [error] says how to present it. */
class PackInstallException(val error: PackError, message: String) : IOException(message)

/**
 * Packs downloaded by the online build, kept in app-private, no-backup storage as the verified APK itself:
 *
 *     noBackupFilesDir/packs/<package>/<versionCode>-<installTime>/base.apk   read-only
 *                                                              /lib/      native libraries for the device ABI, read-only
 *                                                              /pack.properties
 *
 * Nothing here touches the network: [install] takes a file the downloader fetched (or any file), checks it against
 * the index entry (SHA-256, package, version, and pboard's own signing certificate, [PackRules.verify]) and only then
 * moves it into place with one rename; anything else is deleted. A new version gets a new directory (the speech
 * engine's native library can be loaded by one class loader per path only), older ones are removed after it.
 * Both builds read this store, so packs downloaded by the online build keep working after switching builds.
 */
object PackStore {
    data class Stored(val pkg: String, val versionCode: Long, val dir: File, val apk: File, val libDir: File?, val bytes: Long)

    private val _changes = MutableStateFlow(0)
    /** Bumped whenever a pack is installed or removed (downloaded or, as seen by [PackSource], an app). */
    val changes: StateFlow<Int> = _changes
    fun changed() { _changes.value++ }

    private const val APK = "base.apk"
    private const val META = "pack.properties"
    private val VERSION_DIR = Regex("""(\d+)-(\d+)""")
    private val SAFE_LIB = Regex("""[A-Za-z0-9._+-]+\.so""")

    fun root(ctx: Context) = File(ctx.noBackupFilesDir, "packs")

    /** The newest complete stored copy of [pkg]. */
    fun stored(ctx: Context, pkg: String): Stored? {
        val dir = File(root(ctx), pkg)
        val best = dir.listFiles()?.mapNotNull { d ->
            val m = VERSION_DIR.matchEntire(d.name) ?: return@mapNotNull null
            if (!File(d, META).isFile || !File(d, APK).isFile) return@mapNotNull null
            Triple(d, m.groupValues[1].toLong(), m.groupValues[2].toLong())
        }?.maxWithOrNull(compareBy<Triple<File, Long, Long>> { it.second }.thenBy { it.third }) ?: return null
        val d = best.first
        val lib = File(d, "lib").takeIf { it.isDirectory }
        return Stored(pkg, best.second, d, File(d, APK), lib, d.walkTopDown().filter { it.isFile }.sumOf { it.length() })
    }

    /** Every stored pack (one per package). */
    fun all(ctx: Context): List<Stored> =
        root(ctx).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.mapNotNull { stored(ctx, it.name) }.orEmpty()

    fun delete(ctx: Context, pkg: String): Boolean {
        val dir = File(root(ctx), pkg)
        if (dir.parentFile != root(ctx) || !dir.exists()) return false
        val ok = dir.deleteRecursively()
        changed()
        return ok
    }

    /** SHA-256 (lower-case hex) of each certificate that signs the running app's contents (after key rotation). */
    fun appSigners(ctx: Context): List<String> {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return info.signingInfo?.apkContentsSigners.orEmpty().map(::certSha256)
    }

    fun certSha256(s: Signature): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()

    /**
     * Verifies [source] as the pack [expected] and stores it. Call off the main thread (hashes and copies the whole
     * file: about a second per 100 MB on a phone). Throws [PackInstallException]; nothing is left behind on failure.
     */
    @Synchronized
    fun install(ctx: Context, source: InputStream, expected: PackInfo): Stored {
        val root = root(ctx).apply { mkdirs() }
        // leftovers of an install that was killed half-way
        root.listFiles()?.filter { it.name.startsWith(".tmp-") }?.forEach { it.deleteRecursively() }
        val tmp = File(root, ".tmp-" + System.nanoTime())
        try {
            tmp.mkdirs()
            val apk = File(tmp, APK)
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                DigestInputStream(source, digest).use { input -> apk.outputStream().use { input.copyTo(it, 1 shl 16) } }
            } catch (e: IOException) {
                throw PackInstallException(if (lowSpace(e)) PackError.NO_SPACE else PackError.INSTALL, "cannot store the pack: ${e.message}")
            }
            val sha = digest.digest().toHex()
            val pm = ctx.packageManager
            val archive = if (sha == expected.sha256) pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) else null
            val signers = archive?.signingInfo?.apkContentsSigners.orEmpty().map(::certSha256)
            val verdict = PackRules.verify(expected, sha, archive?.packageName, archive?.longVersionCode, signers, appSigners(ctx))
            if (verdict is PackRules.Verdict.Rejected) throw PackInstallException(PackError.VERIFY, verdict.reason)
            val abi = extractLibs(apk, File(tmp, "lib"))
            File(tmp, META).outputStream().use { out ->
                Properties().apply {
                    setProperty("package", expected.pkg)
                    setProperty("versionCode", expected.versionCode.toString())
                    setProperty("sha256", sha)
                    if (abi != null) setProperty("abi", abi)
                }.store(out, null)
            }
            // dex code is only loaded from read-only files (Android 14+)
            apk.setReadOnly()
            val pkgDir = File(root, expected.pkg).apply { mkdirs() }
            val dest = File(pkgDir, "${expected.versionCode}-${System.currentTimeMillis()}")
            if (!tmp.renameTo(dest)) throw PackInstallException(PackError.INSTALL, "cannot move the pack into place")
            pkgDir.listFiles()?.filter { it != dest }?.forEach { it.deleteRecursively() }
            changed()
            return stored(ctx, expected.pkg) ?: throw PackInstallException(PackError.INSTALL, "stored pack not found")
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Extracts `lib/<abi>/` for the device's best ABI the APK has; returns that ABI, or null if it has no native code. */
    private fun extractLibs(apk: File, into: File): String? = ZipFile(apk).use { zip ->
        val byAbi = zip.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("lib/") }
            .groupBy { it.name.split('/').getOrNull(1).orEmpty() }
        if (byAbi.isEmpty()) return null
        val abi = PackRules.pickAbi(Build.SUPPORTED_ABIS.toList(), byAbi.keys)
            ?: throw PackInstallException(PackError.VERIFY, "no native code for this device (${byAbi.keys.joinToString()})")
        into.mkdirs()
        for (e in byAbi.getValue(abi)) {
            val name = e.name.substringAfterLast('/')
            if (e.name != "lib/$abi/$name" || !SAFE_LIB.matches(name)) continue
            val f = File(into, name)
            try {
                zip.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it, 1 shl 16) } }
            } catch (x: IOException) {
                throw PackInstallException(if (lowSpace(x)) PackError.NO_SPACE else PackError.INSTALL, "cannot extract $name: ${x.message}")
            }
            f.setReadOnly()
        }
        abi
    }

    private fun lowSpace(e: IOException) = e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
