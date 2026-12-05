package dev.pboard.settings.screens

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.pboard.R
import dev.pboard.net.PackDownloads
import dev.pboard.packs.JobPhase
import dev.pboard.packs.PackCatalog
import dev.pboard.packs.PackDownloader
import dev.pboard.packs.PackError
import dev.pboard.packs.PackRules
import dev.pboard.packs.PackStatus
import dev.pboard.packs.PackStore
import dev.pboard.packs.statuses
import dev.pboard.settings.Navigator
import dev.pboard.settings.ui.BodyText
import dev.pboard.settings.ui.Category
import dev.pboard.settings.ui.ConfirmDialog
import dev.pboard.settings.ui.PrefRow
import dev.pboard.settings.ui.SettingsPage
import dev.pboard.settings.ui.SettingsType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › Downloads (online build only): every pack pboard can use, with its size and state, and a download /
 * cancel / update / delete action per row; downloaded packs' total size on top. Gboard keeps its on-device models in
 * the background (speech: Wi-Fi only, with a "Download now" for mobile data); pboard downloads only what the user
 * asks for, and asks before using mobile data.
 */
@Composable
fun DownloadsScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val dl = remember { PackDownloads.get(ctx) }
    if (dl == null) { LaunchedEffect(Unit) { nav.pop() }; return }
    val pkgs = remember { PackCatalog.all() }
    val statuses by remember(dl) { dl.statuses(ctx, pkgs) }.collectAsState(initial = emptyMap())
    val catalog by dl.catalog.collectAsState()
    var used by remember { mutableStateOf(0L) }
    LaunchedEffect(statuses) { used = withContext(Dispatchers.IO) { PackStore.all(ctx).sumOf { it.bytes } } }
    LaunchedEffect(Unit) {
        dl.refresh()
        PackStore.changed() // pack apps may have been installed or removed since the last look
    }
    val actions = rememberPackActions(dl)
    SettingsPage(stringResource(R.string.header_downloads), onBack = { nav.pop() }) {
        item {
            BodyText(if (used > 0) stringResource(R.string.downloads_storage, Formatter.formatShortFileSize(ctx, used))
                else stringResource(R.string.downloads_storage_none))
        }
        val c = catalog
        if (c.index == null && c.error != null) item {
            PrefRow(stringResource(R.string.downloads_index_error), summary = errorText(ctx, c.error, null), trailing = {
                IconButton(onClick = { dl.refresh(force = true) }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.pack_action_retry)) }
            })
        }
        fun section(title: Int, list: List<String>) {
            item { Category(ctx.getString(title)) }
            list.forEach { pkg -> item(key = pkg) { PackRow(pkg, statuses[pkg] ?: PackStatus.Checking, actions) } }
        }
        section(R.string.downloads_cat_voice, listOf(PackCatalog.VOICE, PackCatalog.VOICE_ACCURATE))
        section(R.string.downloads_cat_scan, listOf(PackCatalog.SCAN))
        // languages the index does not offer (no released model) are left out unless installed
        section(R.string.downloads_cat_translate, pkgs.filter {
            PackCatalog.translateLanguage(it) != null && statuses[it] != PackStatus.Unavailable(PackStatus.Unavailable.Reason.NOT_LISTED)
        })
        item { BodyText(stringResource(R.string.downloads_privacy)) }
    }
    actions.Dialogs()
}

/** One pack: name, state line, and the action that fits the state. */
@Composable
fun PackRow(pkg: String, status: PackStatus, actions: PackActions) {
    val ctx = LocalContext.current
    val title = PackCatalog.title(ctx, pkg)
    val error = (status as? PackStatus.Failed)?.error ?: (status as? PackStatus.Installed)?.error
    PrefRow(
        title,
        summary = summary(ctx, pkg, status),
        trailing = { PackAction(pkg, title, status, error, actions) },
    )
}

@Composable
private fun PackAction(pkg: String, title: String, status: PackStatus, error: PackError?, actions: PackActions) {
    when (status) {
        is PackStatus.NotDownloaded -> IconButton(onClick = { actions.download(pkg) }) {
            Icon(Icons.Outlined.Download, stringResource(R.string.pack_action_download_desc, title))
        }
        is PackStatus.Active -> Row(verticalAlignment = Alignment.CenterVertically) {
            // Gboard's "Waiting for WiFi" notification offers "Download now" (over mobile data)
            if (status.job.phase == JobPhase.WAITING_FOR_WIFI) TextButton(onClick = { actions.downloadNow(pkg) }) {
                Text(stringResource(R.string.pack_action_download_now), style = SettingsType.label)
            }
            ProgressCancel(status, stringResource(R.string.pack_action_cancel_desc, title)) { actions.cancel(pkg) }
        }
        is PackStatus.Installed -> Row(verticalAlignment = Alignment.CenterVertically) {
            if (status.update != null) {
                TextButton(onClick = { actions.download(pkg) },
                    modifier = Modifier.semantics { contentDescription = actions.ctx.getString(R.string.pack_action_update_desc, title) }) {
                    Text(stringResource(R.string.pack_action_update), style = SettingsType.label)
                }
            } else if (error != null) {
                IconButton(onClick = { actions.download(pkg) }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.pack_action_retry_desc, title)) }
            }
            if (status.local.downloaded) IconButton(onClick = { actions.askDelete(pkg) }) {
                Icon(Icons.Outlined.Delete, stringResource(R.string.pack_action_delete_desc, title))
            }
        }
        is PackStatus.Failed -> if (status.info != null) IconButton(onClick = { actions.download(pkg) }) {
            Icon(Icons.Outlined.Refresh, stringResource(R.string.pack_action_retry_desc, title))
        }
        is PackStatus.Checking -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        is PackStatus.Unavailable -> {}
    }
}

/** Progress ring around a cancel button (determinate once the size is known). */
@Composable
private fun ProgressCancel(status: PackStatus.Active, description: String, onCancel: () -> Unit) {
    Box(contentAlignment = Alignment.Center) {
        val p = status.job.percent
        val installing = status.job.phase == JobPhase.INSTALLING
        if (p >= 0 && status.job.phase == JobPhase.DOWNLOADING) {
            CircularProgressIndicator(progress = { p / 100f }, modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
        } else {
            CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 3.dp)
        }
        if (!installing) IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, description, Modifier.size(18.dp)) }
    }
}

/** The state line under a pack's name. */
fun summary(ctx: Context, pkg: String, status: PackStatus): String {
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    // translation rows sit under their own heading: the language name and its state say enough
    val about = if (PackCatalog.translateLanguage(pkg) != null) "" else PackCatalog.description(ctx, pkg)
    return summaryLines(about, status, ctx, pkg, ::size)
}

private fun summaryLines(about: String, status: PackStatus, ctx: Context, pkg: String, size: (Long) -> String): String {
    fun join(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString("\n")
    return when (status) {
        PackStatus.Checking -> about
        is PackStatus.NotDownloaded -> join(about, size(status.info.sizeBytes))
        is PackStatus.Unavailable -> join(about, ctx.getString(when (status.reason) {
            PackStatus.Unavailable.Reason.NOT_LISTED -> R.string.pack_state_not_listed
            PackStatus.Unavailable.Reason.NOT_FOR_THIS_DEVICE -> R.string.pack_state_wrong_device
            PackStatus.Unavailable.Reason.NEEDS_NEWER_APP -> R.string.pack_state_newer_app
        }))
        is PackStatus.Active -> {
            val j = status.job
            val total = if (j.total > 0) j.total else status.info?.sizeBytes ?: 0L
            when (j.phase) {
                JobPhase.QUEUED -> ctx.getString(R.string.pack_state_queued)
                JobPhase.WAITING_FOR_WIFI -> ctx.getString(R.string.pack_state_waiting_wifi, size(total))
                JobPhase.WAITING_FOR_NETWORK -> ctx.getString(R.string.pack_state_waiting_network)
                JobPhase.DOWNLOADING -> if (j.percent >= 0) ctx.getString(R.string.pack_state_downloading, j.percent, size(total))
                    else ctx.getString(R.string.pack_state_downloading_unknown)
                JobPhase.INSTALLING -> ctx.getString(R.string.pack_state_installing)
                JobPhase.FAILED -> errorText(ctx, j.error ?: PackError.DOWNLOAD, total)
            }
        }
        is PackStatus.Installed -> {
            val line = when {
                !status.local.downloaded -> ctx.getString(R.string.downloads_installed_app)
                status.update != null -> ctx.getString(R.string.pack_state_update, size(status.update.sizeBytes))
                else -> ctx.getString(R.string.pack_state_installed, size(status.local.bytes))
            }
            join(about, line, status.error?.let { errorText(ctx, it, status.update?.sizeBytes) })
        }
        // without the index the page shows the error once, above the list
        is PackStatus.Failed -> if (status.info == null) about else join(about, errorText(ctx, status.error, status.info.sizeBytes))
    }
}

/** The error or unavailability line of [status] alone. */
fun problem(ctx: Context, status: PackStatus): String = when (status) {
    is PackStatus.Failed -> errorText(ctx, status.error, status.info?.sizeBytes)
    else -> summaryLines("", status, ctx, "") { Formatter.formatShortFileSize(ctx, it) }
}

fun errorText(ctx: Context, error: PackError, size: Long?): String = when (error) {
    PackError.NO_NETWORK -> ctx.getString(R.string.pack_error_no_network)
    PackError.SERVER -> ctx.getString(R.string.pack_error_server)
    PackError.DOWNLOAD -> ctx.getString(R.string.pack_error_download)
    PackError.VERIFY -> ctx.getString(R.string.pack_error_verify)
    PackError.NO_SPACE -> if (size != null) ctx.getString(R.string.pack_error_no_space,
        Formatter.formatShortFileSize(ctx, PackRules.spaceNeeded(size))) else ctx.getString(R.string.pack_error_no_space_short)
    PackError.INSTALL -> ctx.getString(R.string.pack_error_install)
}

/** Download / cancel / delete with the questions they need (mobile data, deleting). */
class PackActions internal constructor(val ctx: Context, private val dl: PackDownloader) {
    internal var metered by mutableStateOf<String?>(null)
    internal var deleting by mutableStateOf<String?>(null)

    /** Starts [pkg] at once on Wi-Fi; on mobile data asks first (Gboard waits for Wi-Fi unless told "Download now"). */
    fun download(pkg: String) {
        dl.dismiss(pkg)
        when (PackRules.canStart(dl.network())) {
            PackRules.Start.GO -> dl.start(pkg, allowMetered = false)
            PackRules.Start.ASK_METERED -> metered = pkg
            PackRules.Start.NO_NETWORK -> dl.start(pkg, allowMetered = false) // records the error on the row
        }
    }

    fun cancel(pkg: String) = dl.cancel(pkg)
    /** A download waiting for Wi-Fi goes ahead over mobile data. */
    fun downloadNow(pkg: String) { dl.start(pkg, allowMetered = true) }
    fun askDelete(pkg: String) { deleting = pkg }

    @Composable
    fun Dialogs() {
        val scope = rememberCoroutineScope()
        metered?.let { pkg ->
            val size = dl.catalog.value.index?.byPackage(pkg)?.sizeBytes ?: 0L
            MeteredDialog(
                PackCatalog.title(ctx, pkg), Formatter.formatShortFileSize(ctx, size),
                onNow = { dl.start(pkg, allowMetered = true) }, onWifi = { dl.start(pkg, allowMetered = false) },
                onDismiss = { metered = null },
            )
        }
        deleting?.let { pkg ->
            ConfirmDialog(ctx.getString(R.string.pack_delete_confirm, PackCatalog.title(ctx, pkg)), ctx.getString(R.string.pack_action_delete),
                onConfirm = { scope.launch { withContext(Dispatchers.IO) { PackStore.delete(ctx, pkg) } } },
                onDismiss = { deleting = null })
        }
    }
}

@Composable
fun rememberPackActions(dl: PackDownloader): PackActions {
    val ctx = LocalContext.current
    return remember(dl) { PackActions(ctx, dl) }
}

/** "Download over mobile data?" with the size: Download now / Wait for Wi-Fi / Cancel. */
@Composable
fun MeteredDialog(name: String, size: String, onNow: () -> Unit, onWifi: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerHigh) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 18.dp)) {
                Text(stringResource(R.string.pack_metered_title), style = SettingsType.dialogTitle, color = colors.onSurface)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.pack_metered_text, name, size), style = SettingsType.body, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), style = SettingsType.label) }
                    TextButton(onClick = { onWifi(); onDismiss() }) { Text(stringResource(R.string.pack_action_wait_wifi), style = SettingsType.label) }
                    TextButton(onClick = { onNow(); onDismiss() }) { Text(stringResource(R.string.pack_action_download_now), style = SettingsType.label) }
                }
            }
        }
    }
}

/**
 * A full-width download panel for one pack (Scan text's screen when the scan pack is missing): what it is and its
 * size, then a progress bar with Cancel, errors with Retry. [onReady] runs once the pack is usable.
 */
@Composable
fun PackDownloadPanel(dl: PackDownloader, pkg: String, title: String, text: (String) -> String, onReady: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val status by remember(dl) { dl.statuses(ctx, listOf(pkg)) }.collectAsState(initial = emptyMap())
    val s = status[pkg] ?: PackStatus.Checking
    val actions = rememberPackActions(dl)
    LaunchedEffect(Unit) { dl.refresh() }
    LaunchedEffect(s) { if (s is PackStatus.Installed) onReady() }
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
        val size = (s as? PackStatus.NotDownloaded)?.info?.sizeBytes ?: (s as? PackStatus.Failed)?.info?.sizeBytes
            ?: (s as? PackStatus.Active)?.info?.sizeBytes
        Text(if (size != null) text(Formatter.formatShortFileSize(ctx, size)) else PackCatalog.description(ctx, pkg),
            style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
        when (s) {
            is PackStatus.Active -> {
                val p = s.job.percent
                if (p >= 0 && s.job.phase == JobPhase.DOWNLOADING) LinearProgressIndicator(progress = { p / 100f }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(summary(ctx, pkg, s), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onClose) { Text(stringResource(R.string.pack_action_close)) }
                    if (s.job.phase != JobPhase.INSTALLING) OutlinedButton(onClick = { actions.cancel(pkg) }) { Text(stringResource(R.string.pack_action_cancel)) }
                }
            }
            is PackStatus.Failed, is PackStatus.Unavailable -> {
                Text(problem(ctx, s), style = MaterialTheme.typography.bodyMedium, color = colors.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onClose) { Text(stringResource(R.string.pack_action_close)) }
                    if (s is PackStatus.Failed) Button(onClick = {
                        if (s.info == null) dl.refresh(force = true) else actions.download(pkg)
                    }) { Text(stringResource(R.string.pack_action_retry)) }
                }
            }
            else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.pack_action_not_now)) }
                Button(onClick = { actions.download(pkg) }, enabled = s is PackStatus.NotDownloaded) {
                    Text(stringResource(R.string.pack_action_download))
                }
            }
        }
    }
    actions.Dialogs()
}
