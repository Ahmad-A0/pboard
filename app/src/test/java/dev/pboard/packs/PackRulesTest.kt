package dev.pboard.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackRulesTest {
    private val sha = "a".repeat(64)
    private val voice = PackInfo("voice-en", "dev.pboard.pack.voice.en", 3, "v.apk", 175_000_000, sha, abis = listOf("arm64-v8a"))
    private val arm = listOf("arm64-v8a")
    private val loaded = Catalog(PackIndex(listOf(voice)))
    private val app = 1000L

    private fun status(info: PackInfo? = voice, local: LocalPack? = null, job: JobState? = null, catalog: Catalog = loaded,
                       abis: List<String> = arm, appVersion: Long = app) =
        PackRules.status(info, local, job, catalog, abis, appVersion)

    @Test fun notDownloadedShowsTheIndexEntry() {
        assertEquals(PackStatus.NotDownloaded(voice), status())
    }

    @Test fun indexStillLoadingOrFailed() {
        assertEquals(PackStatus.Checking, status(info = null, catalog = Catalog(loading = true)))
        assertEquals(PackStatus.Failed(PackError.NO_NETWORK, null), status(info = null, catalog = Catalog(error = PackError.NO_NETWORK)))
        assertEquals(PackStatus.Unavailable(PackStatus.Unavailable.Reason.NOT_LISTED), status(info = null))
        // an installed pack is shown as installed whatever the index does
        val local = LocalPack(1, 10, downloaded = true)
        assertEquals(PackStatus.Installed(local, null), status(info = null, local = local, catalog = Catalog(error = PackError.SERVER)))
    }

    @Test fun deviceAndAppVersionLimits() {
        assertEquals(PackStatus.Unavailable(PackStatus.Unavailable.Reason.NOT_FOR_THIS_DEVICE), status(abis = listOf("x86_64")))
        assertEquals(PackStatus.Unavailable(PackStatus.Unavailable.Reason.NEEDS_NEWER_APP), status(info = voice.copy(minAppVersion = 2000)))
    }

    @Test fun activeJobWinsOverEverything() {
        val job = JobState(voice.pkg, 3, JobPhase.DOWNLOADING, 50, 200)
        assertEquals(PackStatus.Active(job, voice), status(job = job, local = LocalPack(2, 1, true)))
        assertEquals(25, job.percent)
        assertEquals(-1, job.copy(total = 0).percent)
    }

    @Test fun updatesOnlyForNewerUsableVersions() {
        val old = LocalPack(2, 170_000_000, downloaded = true)
        assertEquals(PackStatus.Installed(old, voice), status(local = old))
        val same = LocalPack(3, 170_000_000, downloaded = true)
        assertEquals(PackStatus.Installed(same, null), status(local = same))
        // newer version exists but not for this device: no update offered
        assertEquals(PackStatus.Installed(old, null), status(local = old, abis = listOf("x86_64")))
        // a failed update keeps the installed pack and reports the error
        val failed = JobState(voice.pkg, 3, JobPhase.FAILED, error = PackError.VERIFY)
        assertEquals(PackStatus.Installed(old, voice, PackError.VERIFY), status(local = old, job = failed))
    }

    @Test fun failedDownload() {
        val failed = JobState(voice.pkg, 3, JobPhase.FAILED, error = PackError.NO_SPACE)
        assertEquals(PackStatus.Failed(PackError.NO_SPACE, voice), status(job = failed))
    }

    @Test fun newerCopyWins() {
        assertFalse(PackRules.preferDownloaded(null, null))
        assertTrue(PackRules.preferDownloaded(null, 1))
        assertFalse(PackRules.preferDownloaded(1, null))
        assertFalse(PackRules.preferDownloaded(2, 2)) // tie: the installed app
        assertTrue(PackRules.preferDownloaded(2, 3))
        assertFalse(PackRules.preferDownloaded(3, 2))
    }

    @Test fun abiChoiceFollowsDevicePreference() {
        assertEquals("arm64-v8a", PackRules.pickAbi(listOf("arm64-v8a", "armeabi-v7a"), setOf("armeabi-v7a", "arm64-v8a")))
        assertEquals("x86_64", PackRules.pickAbi(listOf("x86_64", "arm64-v8a"), setOf("arm64-v8a", "x86_64")))
        assertNull(PackRules.pickAbi(listOf("x86_64"), setOf("arm64-v8a")))
    }

    @Test fun meteredNetworksAskFirst() {
        assertEquals(PackRules.Start.GO, PackRules.canStart(NetworkKind.UNMETERED))
        assertEquals(PackRules.Start.ASK_METERED, PackRules.canStart(NetworkKind.METERED))
        assertEquals(PackRules.Start.NO_NETWORK, PackRules.canStart(NetworkKind.NONE))
        assertTrue(PackRules.spaceNeeded(100) > 200)
    }

    @Test fun verification() {
        val app = listOf("1c05" + "0".repeat(60))
        fun v(sha256: String = sha, pkg: String? = voice.pkg, version: Long? = 3, signers: List<String> = app) =
            PackRules.verify(voice, sha256, pkg, version, signers, app)
        assertEquals(PackRules.Verdict.Ok, v())
        assertEquals(PackRules.Verdict.Ok, v(sha256 = sha.uppercase(), signers = app.map { it.uppercase() }))
        assertTrue(v(sha256 = "b".repeat(64)) is PackRules.Verdict.Rejected)
        assertTrue(v(pkg = null) is PackRules.Verdict.Rejected)                      // unreadable / badly signed APK
        assertTrue(v(pkg = "dev.pboard.pack.scan") is PackRules.Verdict.Rejected)   // another pack under this name
        assertTrue(v(pkg = "dev.pboard") is PackRules.Verdict.Rejected)
        assertTrue(v(version = 2) is PackRules.Verdict.Rejected)                    // rollback to an older APK
        assertTrue(v(signers = listOf("d".repeat(64))) is PackRules.Verdict.Rejected) // e.g. debug key vs release app
        assertTrue(v(signers = emptyList()) is PackRules.Verdict.Rejected)
        assertTrue(v(signers = app + "d".repeat(64)) is PackRules.Verdict.Rejected)  // extra signer
        assertTrue(PackRules.verify(voice, sha, voice.pkg, 3, app, emptyList()) is PackRules.Verdict.Rejected)
    }
}
