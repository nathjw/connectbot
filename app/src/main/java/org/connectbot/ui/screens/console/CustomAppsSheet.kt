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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.connectbot.R
import org.connectbot.data.SyncCustomApp
import org.connectbot.service.CustomAppsSession
import org.connectbot.service.CustomAppsSession.Outcome
import org.connectbot.service.CustomAppsSession.Request
import org.connectbot.transport.APP_LOOPBACK
import org.connectbot.transport.AppProcess
import org.connectbot.transport.Claim
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsResult.Problem
import org.connectbot.transport.browser
import org.connectbot.transport.phoneAddress
import org.connectbot.util.UrlUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomAppsSheet(
    session: CustomAppsSession,
    isCurrent: () -> Boolean = { true },
    openBrowser: ((String) -> Boolean)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val connections by session.connections.collectAsState()
    val pending by session.pending.collectAsState()
    val operation by session.request.collectAsState()
    val processes by session.processes.collectAsState()
    val change by session.change.collectAsState()
    var stopping by remember { mutableStateOf<Pair<SyncCustomApp, Claim>?>(null) }
    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) session.cancel() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.cancel()
        }
    }
    val result by session.result.collectAsState()
    val load by session.loadOnConnect.collectAsState()
    val listState = rememberLazyListState()
    // Save only navigation, never remote definitions.
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val catalogue = result as? CustomAppsResult.Visible
    val entries = catalogue?.apps.orEmpty()
    val app = selected?.let(entries::getOrNull)
    var prompt by remember { mutableStateOf<ConnectionPrompt?>(null) }
    var problem by remember { mutableStateOf<ConnectionProblem?>(null) }

    fun select(index: Int?) {
        problem = null
        selected = index
    }

    fun dismiss() {
        session.cancel()
        onDismiss()
    }

    fun connect(entry: SyncCustomApp, confirmed: Boolean = false, alternate: Boolean = false, request: Request = Request.Connect) {
        if (lifecycle.currentState != Lifecycle.State.RESUMED || !isCurrent()) return
        prompt = null
        problem = null
        if (request == Request.Connect && !confirmed && entry.port !in catalogue?.managed.orEmpty()) {
            prompt = ConnectionPrompt(entry, false, false)
            return
        }
        session.connect(
            entry,
            confirmed,
            alternate,
            request = request,
            isCurrent = { lifecycle.currentState == Lifecycle.State.RESUMED && isCurrent() },
        ) { outcome ->
            when (outcome) {
                Outcome.REVIEW -> prompt = ConnectionPrompt(entry, false, false)

                Outcome.UNAVAILABLE -> prompt = ConnectionPrompt(entry, true, confirmed, if (request == Request.Start) Request.Check else request)

                Outcome.UPDATED -> Unit

                Outcome.START_REFUSED -> problem = ConnectionProblem(R.string.custom_apps_start_refused)

                Outcome.STOP_FAILED -> problem = ConnectionProblem(R.string.custom_apps_stop_failed)

                Outcome.FAILED -> problem = when (request) {
                    is Request.Stop -> ConnectionProblem(R.string.custom_apps_stop_failed)
                    Request.Connect -> ConnectionProblem(R.string.custom_apps_failed_endpoint, entry)
                    else -> ConnectionProblem(R.string.custom_apps_slow)
                }

                Outcome.INVALID_PATH -> problem = ConnectionProblem(R.string.custom_apps_invalid)

                Outcome.READY -> {
                    val tunnel = session.connections.value[entry] ?: return@connect
                    if (!tunnel.active()) return@connect
                    if (entry.browser) {
                        val url = entry.phoneAddress(tunnel.port) ?: return@connect
                        val opened = openBrowser?.invoke(url) ?: UrlUtils.openUrl(context, url).isSuccess
                        if (opened) return@connect
                        select(entries.indexOf(entry))
                        problem = ConnectionProblem(R.string.custom_apps_no_browser)
                    } else {
                        select(entries.indexOf(entry))
                    }
                }
            }
        }
    }
    fun act(entry: SyncCustomApp) {
        val state = processes[entry]
        when {
            state == AppProcess.Stopped || state is AppProcess.Exited -> connect(entry, request = Request.Start)
            state == AppProcess.Uncertain || (state is AppProcess.Running && (entry.browser || !state.listening)) -> connect(entry, request = Request.Check)
            else -> connect(entry)
        }
    }
    ModalBottomSheet(
        onDismissRequest = ::dismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        BackHandler(enabled = app != null || pending != null) {
            if (pending != null) session.cancel() else select(null)
        }
        change?.let { changed ->
            DefinitionChanged(changed) {
                select(null)
                session.acknowledgeChange()
            }
        }
        stopping?.let { (entry, claim) ->
            ConfirmStop(entry, session.destination, { stopping = null }) {
                stopping = null
                connect(entry, request = Request.Stop(claim))
            }
        }
        prompt?.let { request ->
            ConfirmConnection(request, session.destination, { prompt = null }) {
                connect(request.app, confirmed = !request.alternate || request.confirmed, alternate = request.alternate, request = request.operation)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (app != null) {
                IconButton(onClick = {
                    session.cancel()
                    select(null)
                }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.button_back))
                }
            }
            Text(
                stringResource(R.string.custom_apps_title),
                Modifier.weight(1f).padding(start = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            if (app == null) {
                IconButton(onClick = {
                    problem = null
                    session.refresh()
                }, enabled = result != null && pending == null, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Refresh, stringResource(R.string.custom_apps_refresh))
                }
            }
            IconButton(onClick = ::dismiss, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.custom_apps_close))
            }
        }
        if (pending != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val message = when (operation) {
                    Request.Start -> R.string.custom_apps_starting
                    is Request.Stop -> R.string.custom_apps_stopping
                    else -> R.string.custom_apps_checking
                }
                Text(stringResource(message), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                if (operation == Request.Connect) {
                    TextButton(onClick = session::cancel) { Text(stringResource(R.string.button_cancel)) }
                } else {
                    TextButton(onClick = ::dismiss) { Text(stringResource(R.string.custom_apps_terminal)) }
                }
            }
        }
        problem?.let { failure ->
            Text(
                stringResource(failure.message),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                color = MaterialTheme.colorScheme.error,
            )
            failure.retry?.let { entry ->
                TextButton(onClick = { connect(entry) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(stringResource(R.string.custom_apps_retry))
                }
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
                item {
                    AppDetails(
                        session, app, connections[app]?.port, app.port in catalogue?.managed.orEmpty(), pending == null,
                        processes[app], { act(app) }, { connect(app) }, { stopping = app to it },
                    ) {
                        session.detach(app)
                        select(null)
                    }
                }
            } else {
                item {
                    if (session.saved) {
                        LoadOnConnect(load, session::setLoadOnConnect)
                    } else {
                        Text(stringResource(R.string.custom_apps_temporary), Modifier.padding(20.dp))
                    }
                    HorizontalDivider()
                }
                // A refresh can hide or change an entry. Keep its existing handle closable.
                connections.filterKeys { it !in entries }.forEach { (entry, tunnel) ->
                    item {
                        Column(Modifier.padding(20.dp)) {
                            Text(stringResource(R.string.custom_apps_removed))
                            PhoneAddress(session, entry, tunnel.port, pending == null) { session.detach(entry) }
                        }
                    }
                }
                when (val current = result) {
                    null -> item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.custom_apps_loading), Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    }

                    is Problem -> item { CatalogueMessage(current, session::refresh) }

                    is CustomAppsResult.Visible -> itemsIndexed(current.apps) { index, entry ->
                        AppRow(entry, entry.port in current.managed, entry in connections, pending == null, processes[entry], {
                            select(index)
                        }) {
                            if (entry in connections && !entry.browser) select(index) else act(entry)
                        }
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

private data class ConnectionProblem(val message: Int, val retry: SyncCustomApp? = null)

private data class ConnectionPrompt(val app: SyncCustomApp, val alternate: Boolean, val confirmed: Boolean, val operation: Request = Request.Connect)

@Composable
private fun ConfirmStop(app: SyncCustomApp, destination: String, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.custom_apps_stop_title, displayField(app.name))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(destination, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.custom_apps_port, app.port.toString()))
                Text(stringResource(R.string.custom_apps_impact))
            }
        },
        confirmButton = {
            TextButton(onClick = confirm) { Text(stringResource(R.string.custom_apps_stop), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { Button(onClick = cancel) { Text(stringResource(R.string.button_cancel)) } },
    )
}

@Composable
private fun DefinitionChanged(change: CustomAppsSession.Change, dismiss: () -> Unit) {
    val before = change.before
    val after = change.after
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.custom_apps_changed)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(displayField(before.name))
                if (after == null) {
                    Text(stringResource(R.string.custom_apps_hidden_entry))
                } else {
                    if (before.name != after.name) Text(displayField(after.name))
                    if (before.port != after.port) Text(stringResource(R.string.custom_apps_port_change, before.port.toString(), after.port.toString()))
                    if (before.path != after.path) Detail(stringResource(R.string.custom_apps_path), displayField(after.path))
                    if (before.scriptDigest != after.scriptDigest) Text(stringResource(R.string.custom_apps_script_change))
                    if (before.interactive != after.interactive || before.autoOpen != after.autoOpen) Text(stringResource(R.string.custom_apps_mode_change))
                    Text(stringResource(R.string.custom_apps_recheck))
                }
            }
        },
        confirmButton = { Button(onClick = dismiss) { Text(stringResource(R.string.custom_apps_review)) } },
    )
}

@Composable
private fun ConfirmConnection(request: ConnectionPrompt, destination: String, cancel: () -> Unit, confirm: () -> Unit) {
    val app = request.app
    AlertDialog(
        onDismissRequest = cancel,
        title = {
            Text(
                if (request.alternate) {
                    stringResource(R.string.custom_apps_conflict, app.port.toString())
                } else {
                    stringResource(R.string.custom_apps_review_title)
                },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(displayField(app.name), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(destination, style = MaterialTheme.typography.titleMedium)
                Detail(stringResource(R.string.custom_apps_remote), "$APP_LOOPBACK:${app.port}")
                Text(stringResource(if (request.alternate) R.string.custom_apps_alternate_message else R.string.custom_apps_review_message))
                Text(stringResource(R.string.custom_apps_trust))
            }
        },
        confirmButton = {
            Button(onClick = confirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (request.alternate) R.string.custom_apps_alternate else actionLabel(app, true, false)))
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.button_cancel)) } },
    )
}

private fun processLabel(state: AppProcess?) = when (state) {
    AppProcess.Stopped -> R.string.custom_apps_stopped
    is AppProcess.Running -> if (state.listening) R.string.custom_apps_listening else R.string.custom_apps_running
    is AppProcess.Exited -> if (state.code == 0) R.string.custom_apps_complete else R.string.custom_apps_exit_error
    AppProcess.Uncertain -> R.string.custom_apps_uncertain
    else -> null
}

private fun actionLabel(app: SyncCustomApp, managed: Boolean, connected: Boolean, state: AppProcess? = null) = when {
    connected && !app.browser -> R.string.custom_apps_address
    state == AppProcess.Stopped || state is AppProcess.Exited -> if (app.browser) R.string.custom_apps_launch_app else R.string.custom_apps_start
    state == AppProcess.Uncertain || (state is AppProcess.Running && !state.listening) -> R.string.custom_apps_again
    state is AppProcess.Running && app.browser -> R.string.custom_apps_open
    !managed -> R.string.custom_apps_review
    app.browser -> R.string.custom_apps_open
    else -> R.string.custom_apps_connect
}

@Composable
private fun AppRow(app: SyncCustomApp, managed: Boolean, connected: Boolean, enabled: Boolean, state: AppProcess?, details: () -> Unit, connect: () -> Unit) {
    val name = displayField(app.name)
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.weight(1f)
                    .clickable(enabled = enabled, onClickLabel = stringResource(R.string.custom_apps_details), role = Role.Button, onClick = details)
                    .heightIn(min = 48.dp).padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(if (app.interactive) Icons.Default.Terminal else Icons.Default.Apps, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.custom_apps_port, app.port.toString()), style = MaterialTheme.typography.bodyMedium)
                    val status = processLabel(state) ?: when {
                        app.interactive -> R.string.custom_apps_interactive
                        managed -> R.string.custom_apps_managed
                        else -> R.string.custom_apps_unverified
                    }
                    Text(stringResource(status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (connected) Text(stringResource(R.string.custom_apps_connected), color = MaterialTheme.colorScheme.primary)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
            }
            if (!app.interactive) {
                val label = stringResource(actionLabel(app, managed, connected, state))
                Button(
                    onClick = connect,
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label $name" },
                ) { Text(label) }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun AppDetails(session: CustomAppsSession, app: SyncCustomApp, port: Int?, managed: Boolean, enabled: Boolean, state: AppProcess?, connect: () -> Unit, forward: () -> Unit, stop: (Claim) -> Unit, detach: () -> Unit) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            displayField(app.name),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(stringResource(R.string.custom_apps_port, app.port.toString()))
        if (app.interactive) {
            Text(stringResource(R.string.custom_apps_interactive_hint))
        } else {
            Text(stringResource(processLabel(state) ?: if (managed) R.string.custom_apps_managed else R.string.custom_apps_unverified))
            if (state == AppProcess.Unsupported || state == null) Text(stringResource(R.string.custom_apps_unavailable))
            Detail(stringResource(R.string.custom_apps_remote), "$APP_LOOPBACK:${app.port}")
            if (port != null) PhoneAddress(session, app, port, enabled, detach)
            if (port == null || app.browser || processLabel(state) != null) {
                Button(onClick = connect, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(actionLabel(app, managed, false, state)))
                }
            }
            if (state == AppProcess.Uncertain && port == null) {
                TextButton(onClick = forward, enabled = enabled) { Text(stringResource(R.string.custom_apps_forward)) }
            }
            if (state is AppProcess.Running) {
                TextButton(onClick = { state.claim?.let(stop) }, enabled = enabled && state.claim != null) {
                    Text(stringResource(R.string.custom_apps_stop))
                }
                if (state.claim == null) Text(stringResource(R.string.custom_apps_no_stop))
            }
            Text(stringResource(R.string.custom_apps_trust), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        Text(stringResource(R.string.custom_apps_launch), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Detail(stringResource(R.string.custom_apps_interactive), stringResource(if (app.interactive) R.string.yes else R.string.no))
        Detail(stringResource(R.string.custom_apps_auto), stringResource(if (app.autoOpen) R.string.yes else R.string.no))
        Detail(stringResource(R.string.custom_apps_path), displayField(app.path))
    }
}

@Composable
private fun PhoneAddress(session: CustomAppsSession, app: SyncCustomApp, port: Int, enabled: Boolean, detach: () -> Unit) {
    val label = stringResource(R.string.custom_apps_phone)
    val address = app.phoneAddress(port) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.custom_apps_connected), color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelLarge)
        SelectionContainer { Text(address, style = MaterialTheme.typography.titleMedium) }
        Row {
            TextButton(onClick = { session.copyAddress(app, label) }) {
                Text(stringResource(R.string.custom_apps_copy))
            }
            TextButton(onClick = detach, enabled = enabled) { Text(stringResource(R.string.custom_apps_detach)) }
        }
        Text(stringResource(R.string.custom_apps_keep))
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
