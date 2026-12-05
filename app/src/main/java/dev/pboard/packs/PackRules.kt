package dev.pboard.packs

/** The device's connection as far as downloads care. */
enum class NetworkKind { NONE, UNMETERED, METERED }

/** Why a download did not work out (shown with a retry). */
enum class PackError {
    /** No connection when the index or the pack was needed. */
    NO_NETWORK,
    /** The download server answered with an error, or sent something that is not a pack index. */
    SERVER,
    /** The download itself failed (connection lost for good, HTTP error while downloading). */
    DOWNLOAD,
    /** The file did not match the index's checksum, or is not a pboard pack signed with pboard's key; deleted. */
    VERIFY,
    /** Not enough free storage for the download and its installation. */
    NO_SPACE,
    /** The pack could not be stored after a good download (I/O error). */
    INSTALL,
}

/** What a download job is doing right now. */
enum class JobPhase { QUEUED, WAITING_FOR_WIFI, WAITING_FOR_NETWORK, DOWNLOADING, INSTALLING, FAILED }

/** A download job as the downloader reports it (one per pack; [pkg] is the pack's package name). */
data class JobState(
    val pkg: String,
    val versionCode: Long,
    val phase: JobPhase,
    val done: Long = 0,
    val total: Long = 0,
    val error: PackError? = null,
) {
    val active: Boolean get() = phase != JobPhase.FAILED
    /** 0..100, or -1 while the size is unknown. */
    val percent: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
}

/** A pack present on the device: installed as an app, or downloaded into pboard's storage. */
data class LocalPack(val versionCode: Long, val bytes: Long, val downloaded: Boolean)

/** The index as the downloader currently knows it. */
data class Catalog(val index: PackIndex? = null, val loading: Boolean = false, val error: PackError? = null)

/** Everything the UI shows for one pack. */
sealed interface PackStatus {
    /** The index is still loading and the pack is not on the device. */
    data object Checking : PackStatus
    data class NotDownloaded(val info: PackInfo) : PackStatus
    data class Unavailable(val reason: Reason) : PackStatus {
        enum class Reason { NOT_LISTED, NOT_FOR_THIS_DEVICE, NEEDS_NEWER_APP }
    }
    data class Active(val job: JobState, val info: PackInfo?) : PackStatus
    /** On the device; [update] is a newer version in the index; [error] is a failed update attempt. */
    data class Installed(val local: LocalPack, val update: PackInfo?, val error: PackError? = null) : PackStatus
    data class Failed(val error: PackError, val info: PackInfo?) : PackStatus
}

/** The pure rules of pack downloads (unit-tested in PackRulesTest). */
object PackRules {
    /** Extra room kept free beyond the pack's own bytes (native libraries, the store's metadata, other apps). */
    const val SPACE_MARGIN = 64L shl 20

    fun status(
        info: PackInfo?, local: LocalPack?, job: JobState?, catalog: Catalog, deviceAbis: List<String>, appVersion: Long,
    ): PackStatus {
        val usable = info?.takeIf { it.supports(deviceAbis) && appVersion >= it.minAppVersion }
        if (job != null && job.active) return PackStatus.Active(job, info)
        if (local != null) {
            val update = usable?.takeIf { it.versionCode > local.versionCode }
            return PackStatus.Installed(local, update, job?.error)
        }
        if (job != null) return PackStatus.Failed(job.error ?: PackError.DOWNLOAD, info)
        if (info == null) {
            return if (catalog.index == null && catalog.error == null) PackStatus.Checking
            else if (catalog.index == null) PackStatus.Failed(catalog.error!!, null)
            else PackStatus.Unavailable(PackStatus.Unavailable.Reason.NOT_LISTED)
        }
        if (!info.supports(deviceAbis)) return PackStatus.Unavailable(PackStatus.Unavailable.Reason.NOT_FOR_THIS_DEVICE)
        if (appVersion < info.minAppVersion) return PackStatus.Unavailable(PackStatus.Unavailable.Reason.NEEDS_NEWER_APP)
        return PackStatus.NotDownloaded(info)
    }

    /** Whether the downloaded copy should be used rather than an installed pack app (the newer one wins; ties: the app). */
    fun preferDownloaded(installedVersion: Long?, downloadedVersion: Long?): Boolean =
        downloadedVersion != null && (installedVersion == null || downloadedVersion > installedVersion)

    /** The ABI whose native code to use: the device's most preferred one that the pack has; null if it has none. */
    fun pickAbi(deviceAbis: List<String>, packAbis: Collection<String>): String? = deviceAbis.firstOrNull { it in packAbis }

    /**
     * Free bytes needed in app storage to download and install a pack of [size] bytes: the download (on most
     * devices app-specific external storage shares the data partition), the installed copy, and a margin.
     */
    fun spaceNeeded(size: Long): Long = 2 * size + SPACE_MARGIN

    /** Whether a download may start on [network] right away, must ask first (mobile data), or cannot start. */
    enum class Start { GO, ASK_METERED, NO_NETWORK }

    fun canStart(network: NetworkKind): Start = when (network) {
        NetworkKind.UNMETERED -> Start.GO
        NetworkKind.METERED -> Start.ASK_METERED
        NetworkKind.NONE -> Start.NO_NETWORK
    }

    /** The outcome of checking a downloaded APK against the index and pboard's own signature. */
    sealed interface Verdict {
        data object Ok : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    /**
     * Decides whether a downloaded file may be used as the pack [expected]: same SHA-256 as the index, an APK of the
     * expected package and version, signed by exactly the certificate(s) that sign the running app ([appSigners], the
     * current signers, i.e. after any key rotation: a release app accepts release-signed packs only, a debug build
     * debug-signed ones). Certificates are compared as lower-case hex SHA-256 digests.
     */
    fun verify(
        expected: PackInfo, actualSha256: String, archivePackage: String?, archiveVersion: Long?,
        packSigners: Collection<String>, appSigners: Collection<String>,
    ): Verdict = when {
        !actualSha256.equals(expected.sha256, ignoreCase = true) -> Verdict.Rejected("checksum does not match the index")
        archivePackage == null -> Verdict.Rejected("not a readable, correctly signed APK")
        archivePackage != expected.pkg -> Verdict.Rejected("package $archivePackage, expected ${expected.pkg}")
        archiveVersion != expected.versionCode -> Verdict.Rejected("version $archiveVersion, expected ${expected.versionCode}")
        packSigners.isEmpty() || appSigners.isEmpty() -> Verdict.Rejected("no signing certificate")
        packSigners.map { it.lowercase() }.toSet() != appSigners.map { it.lowercase() }.toSet() ->
            Verdict.Rejected("not signed with pboard's key")
        else -> Verdict.Ok
    }
}
