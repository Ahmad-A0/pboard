package dev.pboard.packs

import android.content.Context
import android.os.Build
import dev.pboard.R
import dev.pboard.ime.translate.TranslateLanguages
import dev.pboard.ime.translate.TranslatePacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

/**
 * Pack downloads as the rest of the app sees them. Implemented only by the online build (src/online,
 * dev.pboard.net.PackDownloads.get); the offline build has no implementation and keeps installing pack apps or
 * importing pack files by hand. Everything here is user-initiated: the index is fetched when a downloads screen or
 * prompt opens, a pack only when the user asks for it.
 */
interface PackDownloader {
    /** The pack index (fetched from the project's releases, cached with its ETag). */
    val catalog: kotlinx.coroutines.flow.StateFlow<Catalog>
    /** Running and failed downloads by package name. */
    val jobs: kotlinx.coroutines.flow.StateFlow<Map<String, JobState>>

    /** Loads the index if it is not loaded or older than a few minutes ([force]: always, e.g. Retry). */
    fun refresh(force: Boolean = false)

    fun network(): NetworkKind

    /**
     * Starts downloading [pkg] (the index must be loaded). [allowMetered] false waits for Wi-Fi when on mobile data.
     * Returns null when the download is queued, else why it cannot start (no network, not enough storage, ...).
     */
    fun start(pkg: String, allowMetered: Boolean): PackError?

    /** Stops a download and deletes what was downloaded. */
    fun cancel(pkg: String)

    /** Forgets a failed download's error. */
    fun dismiss(pkg: String)
}

/** The packs pboard knows how to use, with their user-facing names. */
object PackCatalog {
    const val VOICE = "dev.pboard.pack.voice.en"
    const val VOICE_ACCURATE = "dev.pboard.pack.voice.en.accurate"
    const val SCAN = "dev.pboard.pack.scan"

    fun translate(lang: String) = TranslatePacks.PACKAGE_PREFIX + lang
    fun translateLanguage(pkg: String): String? = pkg.removePrefix(TranslatePacks.PACKAGE_PREFIX).takeIf { it != pkg }

    /** Voice, accurate voice, scan, then every translation language by display name. */
    fun all(): List<String> = listOf(VOICE, VOICE_ACCURATE, SCAN) +
        TranslatePacks.PACK_IDS.sortedBy { TranslateLanguages.displayName(it).lowercase() }.map(::translate)

    fun title(ctx: Context, pkg: String): String = when (pkg) {
        VOICE -> ctx.getString(R.string.pack_voice)
        VOICE_ACCURATE -> ctx.getString(R.string.pack_voice_accurate)
        SCAN -> ctx.getString(R.string.pack_scan)
        else -> translateLanguage(pkg)?.let { TranslateLanguages.displayName(it) } ?: pkg
    }

    fun description(ctx: Context, pkg: String): String = when (pkg) {
        VOICE -> ctx.getString(R.string.pack_voice_about)
        VOICE_ACCURATE -> ctx.getString(R.string.pack_voice_accurate_about)
        SCAN -> ctx.getString(R.string.pack_scan_about)
        else -> ctx.getString(R.string.pack_translate_about)
    }

    fun deviceAbis(): List<String> = Build.SUPPORTED_ABIS.toList()

    fun appVersion(ctx: Context): Long =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode }.getOrDefault(0L)
}

/** Live status of [pkgs] (index, downloads and what is on the device), computed off the main thread. */
fun PackDownloader.statuses(ctx: Context, pkgs: List<String>): Flow<Map<String, PackStatus>> {
    val app = ctx.applicationContext
    val abis = PackCatalog.deviceAbis()
    val version = PackCatalog.appVersion(app)
    return combine(catalog, jobs, PackStore.changes) { c, j, _ ->
        pkgs.associateWith { pkg ->
            PackRules.status(c.index?.byPackage(pkg), PackSource.local(app, pkg), j[pkg], c, abis, version)
        }
    }.flowOn(Dispatchers.IO)
}
