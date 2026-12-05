package dev.pboard.net

import android.widget.Toast
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.pboard.R
import dev.pboard.prefs.MediaContentFilter
import dev.pboard.prefs.Prefs
import dev.pboard.settings.ui.Category
import dev.pboard.settings.ui.ConfirmDialog
import dev.pboard.settings.ui.EnumListPref
import dev.pboard.settings.ui.PrefRow
import dev.pboard.settings.ui.SwitchPref
import dev.pboard.settings.ui.collectAsState

/** Settings › Emojis, Stickers & GIFs: the online build's GIF and sticker search rows (none in the offline build). */
fun LazyListScope.mediaSearchSettings() {
    if (!MediaSearch.available) return
    item { Category(stringResource(R.string.cat_media_search)) }
    item { SwitchPref(Prefs.mediaSearch, stringResource(R.string.media_search), stringResource(R.string.media_search_summary)) }
    item {
        val on by Prefs.mediaSearch.collectAsState()
        val names = mapOf(
            MediaContentFilter.OFF to stringResource(R.string.media_filter_off),
            MediaContentFilter.LOW to stringResource(R.string.media_filter_low),
            MediaContentFilter.MEDIUM to stringResource(R.string.media_filter_medium),
            MediaContentFilter.HIGH to stringResource(R.string.media_filter_high),
        )
        EnumListPref(Prefs.mediaContentFilter, stringResource(R.string.media_safe_search), labels = { names.getValue(it) }, enabled = on)
    }
    item {
        val ctx = LocalContext.current
        var confirm by rememberSaveable { mutableStateOf(false) }
        PrefRow(stringResource(R.string.media_reset), summary = stringResource(R.string.media_reset_summary), onClick = { confirm = true })
        if (confirm) {
            ConfirmDialog(stringResource(R.string.media_reset_confirm), stringResource(R.string.media_reset_action), onConfirm = {
                MediaSearch.resetHistory(ctx)
                Toast.makeText(ctx, R.string.media_reset_done, Toast.LENGTH_SHORT).show()
            }) { confirm = false }
        }
    }
}
