/*
 * ConnectBot: simple, powerful, open-source SSH client for Android
 * Copyright 2026 Kenny Root
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.connectbot.ui.screens.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.connectbot.R
import org.connectbot.data.SyncCustomApp
import org.connectbot.service.CustomAppsSession
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsResult.Problem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomAppsSheet(session: CustomAppsSession, onDismiss: () -> Unit) {
    val result by session.result.collectAsState()
    val load by session.loadOnConnect.collectAsState()
    val listState = rememberLazyListState()
    // Save only navigation, never remote definitions.
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val app = selected?.let { (result as? CustomAppsResult.Visible)?.apps?.getOrNull(it) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        BackHandler(enabled = app != null) { selected = null }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (app != null) {
                IconButton(onClick = { selected = null }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.button_back))
                }
            }
            Text(
                stringResource(R.string.custom_apps_title),
                Modifier.weight(1f).padding(start = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            if (app == null) {
                IconButton(onClick = session::refresh, enabled = result != null, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Refresh, stringResource(R.string.custom_apps_refresh))
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.custom_apps_close))
            }
        }
        LazyColumn(state = if (app == null) listState else rememberLazyListState()) {
            item {
                Text(
                    session.destination,
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
            }
            if (app != null) {
                item { AppDetails(app) }
            } else {
                item {
                    if (session.saved) {
                        LoadOnConnect(load, session::setLoadOnConnect)
                    } else {
                        Text(stringResource(R.string.custom_apps_temporary), Modifier.padding(20.dp))
                    }
                    HorizontalDivider()
                }
                when (val current = result) {
                    null -> item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.custom_apps_loading), Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    }

                    is Problem -> item { CatalogueMessage(current, session::refresh) }

                    is CustomAppsResult.Visible -> itemsIndexed(current.apps) { index, entry ->
                        AppRow(entry) { selected = index }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadOnConnect(enabled: Boolean?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = enabled == true, enabled = enabled != null, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.custom_apps_load), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.custom_apps_scope), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled == true, onCheckedChange = null, enabled = enabled != null)
    }
}

@Composable
private fun CatalogueMessage(problem: Problem, onRetry: () -> Unit) {
    val (title, hint) = when (problem) {
        Problem.EMPTY -> R.string.custom_apps_empty to R.string.custom_apps_setup
        Problem.HIDDEN -> R.string.custom_apps_hidden to R.string.custom_apps_show
        Problem.ABSENT -> R.string.custom_apps_absent to R.string.custom_apps_setup
        Problem.DENIED -> R.string.custom_apps_denied to R.string.custom_apps_permissions
        Problem.MALFORMED -> R.string.custom_apps_malformed to R.string.custom_apps_check
        Problem.UNSUPPORTED -> R.string.custom_apps_unsupported to R.string.custom_apps_check
        Problem.TOO_LARGE -> R.string.custom_apps_large to R.string.custom_apps_limits
        Problem.REJECTED -> R.string.custom_apps_rejected to null
        Problem.TIMEOUT -> R.string.custom_apps_timeout to null
        Problem.FAILED -> R.string.custom_apps_failed to null
    }
    Column(Modifier.padding(20.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        if (hint != null) Text(stringResource(hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
        val setup = problem == Problem.EMPTY || problem == Problem.HIDDEN || problem == Problem.ABSENT
        Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(if (setup) R.string.custom_apps_refresh else R.string.custom_apps_retry))
        }
    }
}

private const val MAX_DISPLAY_CHARS = 256

// Limit the input to text measurement, including for TalkBack, without changing the catalogue.
@Composable
private fun displayField(value: String): String {
    if (value.length <= MAX_DISPLAY_CHARS) return value
    val end = if (value[MAX_DISPLAY_CHARS - 1].isHighSurrogate()) MAX_DISPLAY_CHARS - 1 else MAX_DISPLAY_CHARS
    return stringResource(R.string.custom_apps_truncated, value.substring(0, end))
}

@Composable
private fun AppRow(app: SyncCustomApp, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.custom_apps_details), role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(if (app.interactive) Icons.Default.Terminal else Icons.Default.Apps, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(displayField(app.name), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.custom_apps_port, app.port.toString()), style = MaterialTheme.typography.bodyMedium)
            if (app.interactive) Text(stringResource(R.string.custom_apps_interactive), color = MaterialTheme.colorScheme.primary)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
private fun AppDetails(app: SyncCustomApp) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            displayField(app.name),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(stringResource(R.string.custom_apps_port, app.port.toString()))
        Text(stringResource(R.string.custom_apps_launch), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Detail(stringResource(R.string.custom_apps_interactive), stringResource(if (app.interactive) R.string.yes else R.string.no))
        Detail(stringResource(R.string.custom_apps_auto), stringResource(if (app.autoOpen) R.string.yes else R.string.no))
        Detail(stringResource(R.string.custom_apps_path), displayField(app.path))
        HorizontalDivider()
        Text(stringResource(R.string.custom_apps_read_only), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
