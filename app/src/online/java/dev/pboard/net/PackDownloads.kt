package dev.pboard.net

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import android.widget.Toast
import dev.pboard.BuildConfig
import dev.pboard.R
import dev.pboard.packs.Catalog
import dev.pboard.packs.JobPhase
import dev.pboard.packs.JobState
import dev.pboard.packs.NetworkKind
import dev.pboard.packs.PackCatalog
import dev.pboard.packs.PackDownloader
import dev.pboard.packs.PackError
import dev.pboard.packs.PackIndex
import dev.pboard.packs.PackInfo
import dev.pboard.packs.PackInstallException
import dev.pboard.packs.PackRules
import dev.pboard.packs.PackStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online build: pack downloads (facade; the offline build's PackDownloads has the same API and no implementation).
 *
 * Packs are the same signed APKs that can be installed by hand, published with an `index.json` as the assets of the
 * project's GitHub release tagged `packs`. The index is fetched only when a downloads screen or prompt opens; a pack
 * only when the user asks for it. Nothing about the user is sent: plain GETs of public files.
 */
object PackDownloads {
    /** This build can download packs. */
    const val AVAILABLE = true

    /** Where the index lives; pack files are resolved relative to it. */
    const val INDEX_URL = "https://github.com/Ahmad-A0/pboard/releases/download/packs/index.json"

    @Volatile private var instance: GithubPackDownloader? = null

    fun get(ctx: Context): PackDownloader? = impl(ctx)

    internal fun impl(ctx: Context): GithubPackDownloader =
        instance ?: synchronized(this) { instance ?: GithubPackDownloader(ctx.applicationContext).also { instance = it } }
}

/**
 * Downloads run in Android's DownloadManager (resumable, survives pboard's process, shows its own progress
 * notification, waits for Wi-Fi when asked) into app-specific external storage. When one completes, the file is
 * verified and moved into [PackStore] (app-private storage), then the download is deleted.
 */
internal class GithubPackDownloader(private val app: Context) : PackDownloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dm = app.getSystemService(DownloadManager::class.java)
    private val prefs: SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val finishing = Mutex()

    private val cacheDir get() = PackStore.root(app).apply { mkdirs() }
    private val cachedBody get() = File(cacheDir, ".index.json")
    private val cachedEtag get() = File(cacheDir, ".index.etag")

    private val _catalog = MutableStateFlow(Catalog(index = runCatching { PackIndex.parse(cachedBody.readText()) }.getOrNull()))
    override val catalog: StateFlow<Catalog> = _catalog
    private val _jobs = MutableStateFlow<Map<String, JobState>>(emptyMap())
    override val jobs: StateFlow<Map<String, JobState>> = _jobs
    @Volatile private var fetchedAt = 0L
    private var poller: Job? = null

    init {
        records().forEach { r -> _jobs.update { it + (r.info.pkg to JobState(r.info.pkg, r.info.versionCode, JobPhase.QUEUED, 0, r.info.sizeBytes)) } }
        if (records().isNotEmpty()) ensurePolling()
        scope.launch { dropOrphans() }
    }

    /** Removes downloads of pboard's that no record points to (e.g. a record lost to an app update), with their files. */
    private fun dropOrphans() = runCatching {
        val known = records().map { it.id }.toSet()
        val orphans = dm.query(DownloadManager.Query())?.use { c ->
            buildList { while (c.moveToNext()) c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)).let { if (it !in known) add(it) } }
        }.orEmpty()
        if (orphans.isNotEmpty()) dm.remove(*orphans.toLongArray())
    }

    // ------------------------------------------------------------------ index

    private fun indexUrl(): String {
        // Debug builds only: a local test server (tools/packs/serve_test_packs.sh writes this file with adb run-as).
        if (BuildConfig.DEBUG) File(cacheDir, ".index-url").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return PackDownloads.INDEX_URL
    }

    override fun refresh(force: Boolean) {
        val c = _catalog.value
        if (c.loading) return
        if (!force && c.index != null && System.currentTimeMillis() - fetchedAt < FRESH_MS) return
        _catalog.value = c.copy(loading = true, error = null)
        scope.launch {
            val result = runCatching { fetchIndex() }
            result.onSuccess { idx ->
                fetchedAt = System.currentTimeMillis()
                _catalog.value = Catalog(idx)
            }.onFailure { e ->
                Log.w(TAG, "pack index: ${e.message}")
                val error = if (network() == NetworkKind.NONE || e is java.net.UnknownHostException) PackError.NO_NETWORK else PackError.SERVER
                _catalog.value = Catalog(_catalog.value.index, loading = false, error = error)
            }
        }
    }

    private fun fetchIndex(): PackIndex {
        val conn = URL(indexUrl()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "pboard")
            conn.setRequestProperty("Accept", "application/json")
            val etag = cachedEtag.takeIf { it.isFile && cachedBody.isFile }?.readText()?.trim()
            if (!etag.isNullOrEmpty()) conn.setRequestProperty("If-None-Match", etag)
            when (val code = conn.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> return PackIndex.parse(cachedBody.readText())
                HttpURLConnection.HTTP_OK -> {
                    val bytes = conn.inputStream.use { it.readNBytesCompat(MAX_INDEX_BYTES) }
                    val text = bytes.decodeToString()
                    val idx = PackIndex.parse(text)
                    File(cacheDir, ".index.json.tmp").apply { writeBytes(bytes); renameTo(cachedBody) }
                    conn.getHeaderField("ETag")?.let { cachedEtag.writeText(it) } ?: cachedEtag.delete()
                    return idx
                }
                else -> throw IOException("HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    // ------------------------------------------------------------------ downloads

    override fun network(): NetworkKind {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return NetworkKind.NONE
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return NetworkKind.NONE) ?: return NetworkKind.NONE
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkKind.NONE
        return if (cm.isActiveNetworkMetered) NetworkKind.METERED else NetworkKind.UNMETERED
    }

    override fun start(pkg: String, allowMetered: Boolean): PackError? {
        val info = _catalog.value.index?.byPackage(pkg) ?: return if (network() == NetworkKind.NONE) PackError.NO_NETWORK else PackError.SERVER
        if (network() == NetworkKind.NONE) return PackError.NO_NETWORK.also { fail(info, it) }
        val ext = app.getExternalFilesDir(null) ?: return PackError.NO_SPACE.also { fail(info, it) }
        if (free(app.noBackupFilesDir) < PackRules.spaceNeeded(info.sizeBytes) || free(ext) < info.sizeBytes + PackRules.SPACE_MARGIN) {
            return PackError.NO_SPACE.also { fail(info, it) }
        }
        cancel(pkg)
        File(ext, "packs/${info.file}").apply { parentFile?.mkdirs(); delete() }
        val url = URL(URL(indexUrl()), info.file).toString()
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(app.getString(R.string.pack_notification_title, PackCatalog.title(app, pkg)))
            .setDescription(app.getString(R.string.app_name))
            // the system's notification shows progress; on completion pboard installs the pack itself (a "completed"
            // notification would offer to open the APK with the package installer)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(app, null, "packs/${info.file}")
            .setMimeType("application/octet-stream")
            .setAllowedOverMetered(allowMetered)
            .setAllowedOverRoaming(allowMetered)
        val id = try { dm.enqueue(req) } catch (e: Exception) {
            Log.w(TAG, "enqueue failed", e)
            return PackError.DOWNLOAD.also { fail(info, it) }
        }
        save(Record(id, info, allowMetered))
        val waiting = !allowMetered && network() == NetworkKind.METERED
        setJob(JobState(pkg, info.versionCode, if (waiting) JobPhase.WAITING_FOR_WIFI else JobPhase.QUEUED, 0, info.sizeBytes))
        ensurePolling()
        return null
    }

    override fun cancel(pkg: String) {
        record(pkg)?.let { runCatching { dm.remove(it.id) } }
        forget(pkg)
        _jobs.update { it - pkg }
    }

    override fun dismiss(pkg: String) {
        if (_jobs.value[pkg]?.phase == JobPhase.FAILED) _jobs.update { it - pkg }
    }

    private fun fail(info: PackInfo, error: PackError) =
        setJob(JobState(info.pkg, info.versionCode, JobPhase.FAILED, 0, info.sizeBytes, error))

    private fun setJob(j: JobState) = _jobs.update { it + (j.pkg to j) }

    private fun free(dir: File) = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    @Synchronized
    private fun ensurePolling() {
        if (poller?.isActive == true) return
        poller = scope.launch {
            while (isActive) {
                val recs = records()
                if (recs.isEmpty()) break
                var waitingOnly = true
                for (r in recs) if (poll(r)) waitingOnly = false
                // fast while someone watches a download; slowly while only waiting for Wi-Fi (completion also
                // arrives through PackDownloadReceiver)
                delay(if (_jobs.subscriptionCount.value > 0 || !waitingOnly) POLL_MS else IDLE_POLL_MS)
            }
        }
    }

    /** Updates one job from DownloadManager; true while bytes are moving. */
    private suspend fun poll(r: Record): Boolean {
        val q = DownloadManager.Query().setFilterById(r.id)
        val row = runCatching {
            dm.query(q)?.use { c ->
                if (!c.moveToFirst()) null
                else Row(
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                )
            }
        }.getOrNull()
        val pkg = r.info.pkg
        if (row == null) { forget(pkg); _jobs.update { it - pkg }; return false } // removed from the system's Downloads
        val total = if (row.total > 0) row.total else r.info.sizeBytes
        when (row.status) {
            // Wi-Fi-only downloads wait as PENDING (a job constraint), not as PAUSED_QUEUED_FOR_WIFI, on current Android
            DownloadManager.STATUS_PENDING -> setJob(JobState(pkg, r.info.versionCode,
                if (!r.allowMetered && network() == NetworkKind.METERED) JobPhase.WAITING_FOR_WIFI else JobPhase.QUEUED, row.done, total))
            DownloadManager.STATUS_RUNNING -> { setJob(JobState(pkg, r.info.versionCode, JobPhase.DOWNLOADING, row.done, total)); return true }
            DownloadManager.STATUS_PAUSED -> setJob(JobState(pkg, r.info.versionCode, when (row.reason) {
                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> JobPhase.WAITING_FOR_WIFI
                DownloadManager.PAUSED_WAITING_FOR_NETWORK, DownloadManager.PAUSED_WAITING_TO_RETRY -> JobPhase.WAITING_FOR_NETWORK
                else -> JobPhase.QUEUED
            }, row.done, total))
            DownloadManager.STATUS_SUCCESSFUL -> { finish(r); return true }
            DownloadManager.STATUS_FAILED -> {
                Log.w(TAG, "download of $pkg failed: reason ${row.reason}")
                runCatching { dm.remove(r.id) }
                forget(pkg)
                val error = when {
                    row.reason == DownloadManager.ERROR_INSUFFICIENT_SPACE -> PackError.NO_SPACE
                    row.reason >= 400 -> PackError.SERVER
                    network() == NetworkKind.NONE -> PackError.NO_NETWORK
                    else -> PackError.DOWNLOAD
                }
                fail(r.info, error)
            }
        }
        return false
    }

    /** DownloadManager reported [id] done (PackDownloadReceiver). */
    fun onComplete(id: Long, done: () -> Unit) {
        val r = records().firstOrNull { it.id == id }
        if (r == null) { done(); return }
        scope.launch {
            try { poll(r) } finally { done() }
        }
    }

    /** Verifies the downloaded file and moves it into the store; the download itself is deleted either way. */
    private suspend fun finish(r: Record) = finishing.withLock {
        if (record(r.info.pkg)?.id != r.id) return@withLock // already handled
        val pkg = r.info.pkg
        setJob(JobState(pkg, r.info.versionCode, JobPhase.INSTALLING, r.info.sizeBytes, r.info.sizeBytes))
        val file = runCatching {
            dm.query(DownloadManager.Query().setFilterById(r.id))?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)) else null
            }
        }.getOrNull()?.let { Uri.parse(it).path }?.let(::File)
        try {
            if (file == null || !file.isFile) throw PackInstallException(PackError.DOWNLOAD, "downloaded file missing")
            FileInputStream(file).use { PackStore.install(app, it, r.info) }
            Log.i(TAG, "installed $pkg ${r.info.versionCode}")
            forget(pkg)
            _jobs.update { it - pkg }
            main.post { Toast.makeText(app, app.getString(R.string.pack_ready, PackCatalog.title(app, pkg)), Toast.LENGTH_SHORT).show() }
        } catch (e: PackInstallException) {
            Log.w(TAG, "rejected $pkg: ${e.message}")
            forget(pkg)
            fail(r.info, e.error)
        } catch (e: IOException) {
            Log.w(TAG, "install of $pkg failed", e)
            forget(pkg)
            fail(r.info, PackError.INSTALL)
        } finally {
            runCatching { dm.remove(r.id) }
            file?.delete()
        }
    }

    // ------------------------------------------------------------------ persisted download records

    private data class Row(val status: Int, val reason: Int, val done: Long, val total: Long)

    /** One queued download: its DownloadManager id and the index entry it must match. */
    private data class Record(val id: Long, val info: PackInfo, val allowMetered: Boolean)

    private fun save(r: Record) {
        val i = r.info
        prefs.edit().putString(KEY + i.pkg, listOf(r.id, i.name, i.versionCode, i.file, i.sizeBytes, i.sha256, if (r.allowMetered) 1 else 0).joinToString("|")).apply()
    }

    private fun record(pkg: String): Record? = prefs.getString(KEY + pkg, null)?.let { parse(pkg, it) }

    private fun records(): List<Record> = prefs.all.keys.filter { it.startsWith(KEY) }.mapNotNull { record(it.removePrefix(KEY)) }

    private fun forget(pkg: String) { prefs.edit().remove(KEY + pkg).apply() }

    private fun parse(pkg: String, s: String): Record? {
        val p = s.split('|')
        if (p.size != 7) return null
        val id = p[0].toLongOrNull() ?: return null
        return Record(id, PackInfo(p[1], pkg, p[2].toLongOrNull() ?: return null, p[3], p[4].toLongOrNull() ?: return null, p[5]), p[6] == "1")
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("index too large")
        }
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "PboardPacks"
        private const val PREFS = "pack_downloads"
        private const val KEY = "job."
        private const val TIMEOUT_MS = 15_000
        private const val MAX_INDEX_BYTES = 1 shl 20
        private const val FRESH_MS = 5 * 60_000L
        private const val POLL_MS = 400L
        private const val IDLE_POLL_MS = 30_000L
    }
}

/**
 * The system's download notifications: a finished download is installed right away (even if pboard's process was
 * gone); a tap on the progress notification opens Settings › Downloads. Only the download provider may send these
 * (android:permission in src/online/AndroidManifest.xml).
 */
class PackDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            DownloadManager.ACTION_DOWNLOAD_COMPLETE -> {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (id < 0) return
                val pending = goAsync()
                PackDownloads.impl(context).onComplete(id) { pending.finish() }
            }
            DownloadManager.ACTION_NOTIFICATION_CLICKED -> {
                context.startActivity(
                    Intent(context, dev.pboard.SettingsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra(dev.pboard.ime.PboardIme.SETTINGS_ROUTE_EXTRA, "downloads"),
                )
            }
        }
    }
}
