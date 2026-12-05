package dev.pboard.packs

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One usable copy of a pack: an installed pack app signed with pboard's key, or a verified download in [PackStore].
 * Loaders (voice, scan, translation) read its [assets] and load code from [apkPath] with native libraries from
 * [libDir]; [stamp] changes whenever the copy in use changes (new version, reinstall, switch between app and download).
 */
class PackHandle internal constructor(
    val pkg: String,
    val versionCode: Long,
    val apkPath: String,
    val libDir: String?,
    val downloaded: Boolean,
    val stamp: String,
    val bytes: Long,
    private val openAssets: () -> AssetManager,
) {
    /** The pack APK's assets (created on first use, then kept with this handle). */
    val assets: AssetManager by lazy(openAssets)
}

/** Finds packs, installed or downloaded; when both exist the higher versionCode wins ([PackRules.preferDownloaded]). */
object PackSource {
    private val cache = ConcurrentHashMap<String, PackHandle>()

    /**
     * The pack [pkg] if present and usable. With [lib], the copy must have that native library for this device's ABI
     * (an installed pack app built for another ABI is skipped).
     */
    fun resolve(ctx: Context, pkg: String, lib: String? = null): PackHandle? {
        val app = installedApp(ctx, pkg, lib)
        val stored = PackStore.stored(ctx, pkg)?.takeIf { s -> lib == null || s.libDir?.let { File(it, lib).isFile } == true }
        val handle = if (PackRules.preferDownloaded(app?.versionCode, stored?.versionCode)) stored?.let { downloaded(ctx, it) } else app
        if (handle == null) { cache.remove(pkg); return null }
        val old = cache[pkg]
        if (old != null && old.stamp == handle.stamp) return old
        cache[pkg] = handle
        return handle
    }

    /** What the downloads UI shows for [pkg] (null if neither installed nor downloaded). */
    fun local(ctx: Context, pkg: String): LocalPack? =
        resolve(ctx, pkg)?.let { LocalPack(it.versionCode, it.bytes, it.downloaded) }

    private fun installedApp(ctx: Context, pkg: String, lib: String?): PackHandle? {
        val pm = ctx.packageManager
        val info = try { pm.getPackageInfo(pkg, 0) } catch (e: PackageManager.NameNotFoundException) { return null }
        if (pm.checkSignatures(ctx.packageName, pkg) != PackageManager.SIGNATURE_MATCH) return null
        val ai = info.applicationInfo ?: return null
        if (lib != null && ai.nativeLibraryDir?.let { File(it, lib).isFile } != true) return null
        return PackHandle(pkg, info.longVersionCode, ai.sourceDir, ai.nativeLibraryDir, downloaded = false,
            stamp = "app:${info.lastUpdateTime}", bytes = File(ai.sourceDir).length()) {
            ctx.createPackageContext(pkg, 0).assets
        }
    }

    private fun downloaded(ctx: Context, s: PackStore.Stored): PackHandle {
        val apk = s.apk.path
        return PackHandle(s.pkg, s.versionCode, apk, s.libDir?.path, downloaded = true, stamp = "dl:${s.dir.name}", bytes = s.bytes) {
            // The stored APK is not installed: its resources are opened from an archive ApplicationInfo.
            val pm = ctx.packageManager
            val ai = pm.getPackageArchiveInfo(apk, 0)?.applicationInfo ?: error("cannot read $apk")
            ai.sourceDir = apk
            ai.publicSourceDir = apk
            pm.getResourcesForApplication(ai).assets
        }
    }
}
