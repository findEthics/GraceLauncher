package com.galaxyrio.gracelauncher.assistant

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun newsSourcesStore(context: Context) = NewsSourcesStore(context.getSharedPreferences("news_sources", Context.MODE_PRIVATE))

@StringRes private fun NewsRegion.label() = when (this) {
    NewsRegion.WORLD -> R.string.news_region_world; NewsRegion.UK -> R.string.news_region_uk; NewsRegion.EU -> R.string.news_region_eu
    NewsRegion.USA -> R.string.news_region_usa; NewsRegion.INDIA -> R.string.news_region_india; NewsRegion.AUSTRALIA -> R.string.news_region_australia
    NewsRegion.JAPAN -> R.string.news_region_japan; NewsRegion.CHINA -> R.string.news_region_china
}

@StringRes private fun NewsTopic.label() = when (this) {
    NewsTopic.TOP -> R.string.news_topic_top; NewsTopic.WORLD -> R.string.news_topic_world; NewsTopic.POLITICS -> R.string.news_topic_politics
    NewsTopic.BUSINESS -> R.string.news_topic_business; NewsTopic.TECH -> R.string.news_topic_tech; NewsTopic.SCIENCE -> R.string.news_topic_science
    NewsTopic.HEALTH -> R.string.news_topic_health; NewsTopic.SPORTS -> R.string.news_topic_sports; NewsTopic.ENTERTAINMENT -> R.string.news_topic_entertainment
}

/** Number of active feeds, for the Offline assistant row subtitle. */
@Composable
internal fun rememberNewsActiveCount(): Int {
    val context = LocalContext.current.applicationContext
    return remember(context) { newsSourcesStore(context).read().activeFeeds().size }
}

/** Dedicated "News category" page: regions × topics chips, per-feed checkboxes, own feed URLs. Every change is saved immediately. */
@Composable
fun NewsCategorySettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { newsSourcesStore(context) }
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf(store.read()) }
    var message by remember { mutableStateOf<String?>(null) }
    var url by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val capText = { n: Int -> context.getString(R.string.news_cap_message, n, MAX_ACTIVE_FEEDS) }

    fun apply(edit: NewsEdit) {
        when (edit) {
            is NewsEdit.Ok -> { store.write(edit.selection); selection = edit.selection; message = null }
            is NewsEdit.OverCap -> message = capText(edit.count)
            NewsEdit.TooManyCustom -> status = context.getString(R.string.news_error_too_many_custom, MAX_CUSTOM_FEEDS)
            NewsEdit.Duplicate -> status = context.getString(R.string.news_error_duplicate)
        }
    }

    fun add() {
        if (probing != null) return
        val raw = url.trim()
        if (raw.isEmpty()) return
        status = context.getString(R.string.news_add_progress)
        probing = scope.launch {
            try {
                when (val r = probeFeed(raw, System.currentTimeMillis(), HttpNewsFetcher::get)) {
                    is NewsProbe.Failure -> status = context.getString(when (r.reason) {
                        NewsProbe.Reason.INVALID -> R.string.news_error_invalid; NewsProbe.Reason.NOT_HTTPS -> R.string.news_error_not_https
                        NewsProbe.Reason.LOCAL -> R.string.news_error_local; NewsProbe.Reason.NOT_A_FEED -> R.string.news_error_not_feed
                        NewsProbe.Reason.FETCH_FAILED -> R.string.news_error_fetch
                    })
                    is NewsProbe.Success -> {
                        val before = selection
                        status = null
                        apply(selection.addCustom(CustomFeed(NewsFeedUrl.customId(r.url), r.url, r.title)))
                        if (selection !== before) { status = context.getString(R.string.news_add_success, r.title, r.url); url = "" }
                        else if (status == null) status = message
                    }
                }
            } finally { probing = null }
        }
    }

    val visible = selection.visibleCatalog()
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.news_regions), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NewsRegion.entries.forEach { r ->
                FilterChip(selected = r in selection.regions, onClick = { apply(selection.toggleRegion(r)) },
                    label = { Text(stringResource(r.label())) }, modifier = Modifier.testTag("news_region_${r.name}"))
            }
        }
        Text(stringResource(R.string.news_topics), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NewsTopic.entries.forEach { t ->
                FilterChip(selected = t in selection.topics, onClick = { apply(selection.toggleTopic(t)) },
                    label = { Text(stringResource(t.label())) }, modifier = Modifier.testTag("news_topic_${t.name}"))
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.news_active_feeds, selection.activeFeeds().size, MAX_ACTIVE_FEEDS), Modifier.testTag("news_active_header"),
            style = MaterialTheme.typography.titleMedium)
        message?.let { Text(it, Modifier.testTag("news_cap_message"), color = MaterialTheme.colorScheme.error) }
        NewsRegion.entries.filter { r -> visible.any { it.region == r } }.forEach { region ->
            Text(stringResource(region.label()), style = MaterialTheme.typography.labelLarge)
            visible.filter { it.region == region }.forEach { feed ->
                val checked = selection.isChecked(feed)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("news_feed_${feed.id}")
                    .toggleable(value = checked, role = Role.Checkbox, onValueChange = { apply(selection.setChecked(feed, it)) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(feed.publisher)
                        Text(feed.topics.joinToString(", ") { context.getString(it.label()) }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (selection.custom.isNotEmpty()) {
            Text(stringResource(R.string.news_custom_feeds), style = MaterialTheme.typography.labelLarge)
            selection.custom.forEach { feed ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("news_custom_${feed.id}"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(feed.title)
                        Text(feed.url, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { selection = selection.removeCustom(feed.id).also(store::write) }) {
                        Text(stringResource(R.string.news_remove_feed, feed.title))
                    }
                }
            }
        }
        HorizontalDivider()
        OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("news_add_url"),
            label = { Text(stringResource(R.string.news_add_label)) }, placeholder = { Text(stringResource(R.string.news_add_hint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }))
        Button(enabled = probing == null, onClick = ::add, modifier = Modifier.testTag("news_add_button")) { Text(stringResource(R.string.news_add_button)) }
        if (probing != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        status?.let { Text(it, Modifier.testTag("news_add_status")) }
        OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.testTag("news_reset")) { Text(stringResource(R.string.news_reset)) }
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(stringResource(R.string.news_reset_title)) },
        text = { Text(stringResource(R.string.news_reset_confirm)) },
        confirmButton = {
            TextButton(modifier = Modifier.testTag("news_reset_confirm"), onClick = {
                confirmReset = false; store.reset(); selection = NewsSelection.DEFAULT; message = null; status = null
            }) { Text(stringResource(R.string.news_reset_action)) }
        },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.assistant_cancel)) } },
    )
}
