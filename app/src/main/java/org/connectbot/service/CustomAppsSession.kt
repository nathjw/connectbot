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

package org.connectbot.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.data.EntityIds
import org.connectbot.data.SyncCustomApp
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.transport.AppTunnel
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import org.connectbot.transport.browser
import org.connectbot.transport.phoneAddress
import java.util.UUID

/** One authenticated transport. Only the opt-in survives disconnect or replacement. */
internal class CustomAppsSession(
    private val context: Context,
    private val source: CustomAppsSource,
    parent: CoroutineScope,
    private val dispatchers: CoroutineDispatchers,
) {
    val id = UUID.randomUUID().toString()
    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(lifetime + dispatchers.io)
    private val account = source.host
    val destination = with(account) {
        val address = if (':' in hostname) "[$hostname]" else hostname
        "$username@$address" + if (port == 22) "" else ":$port"
    }
    val saved = !account.isTemporary && account.id != EntityIds.NONE
    private val key = with(account) { "$id:$port:${Uri.encode(username)}:${Uri.encode(hostname)}" }
    private lateinit var preferences: SharedPreferences
    private val _loadOnConnect = MutableStateFlow<Boolean?>(null)
    val loadOnConnect = _loadOnConnect.asStateFlow()
    private val _result = MutableStateFlow<CustomAppsResult?>(null)
    val result = _result.asStateFlow()
    private var readJob: Job? = null
    private val _connections = MutableStateFlow<Map<SyncCustomApp, AppTunnel>>(emptyMap())
    val connections = _connections.asStateFlow()
    private val _pending = MutableStateFlow<SyncCustomApp?>(null)
    val pending = _pending.asStateFlow()
    private var action: Job? = null

    init {
        if (saved) {
            scope.launch {
                // Separate from backed-up/default preferences and repository sync.
                preferences = context.getSharedPreferences("custom_apps", Context.MODE_PRIVATE)
                val enabled = preferences.getBoolean(key, false)
                _loadOnConnect.value = enabled
                if (enabled) open()
            }
        }
    }

    fun setLoadOnConnect(enabled: Boolean) {
        if (!lifetime.isActive || _loadOnConnect.value == null) return
        // Preferences have already loaded on IO. apply() persists the change asynchronously.
        preferences.edit {
            if (enabled) putBoolean(key, true) else remove(key)
        }
        _loadOnConnect.value = enabled
    }

    @Synchronized
    fun open() {
        if (readJob == null) refresh()
    }

    @Synchronized
    fun refresh() {
        if (!lifetime.isActive || readJob?.isActive == true || action?.isCompleted == false) return
        _result.value = null
        readJob = scope.launch {
            val catalogue = source.read()
            val result = if (catalogue is CustomAppsResult.Visible && source.tunnels != null) {
                val ports = catalogue.apps.filterNot { it.interactive }.map { it.port }
                catalogue.copy(managed = source.tunnels.managedPorts(ports))
            } else {
                catalogue
            }
            synchronized(this@CustomAppsSession) {
                if (lifetime.isActive) _result.value = result
            }
        }
    }

    enum class Outcome { READY, REVIEW, UNAVAILABLE, FAILED, INVALID_PATH }

    // This job belongs to the connection. The sheet cancels it on pause/dismissal.
    // Only completed tunnels survive a detached UI. No launch event is replayed.
    @Synchronized
    fun connect(
        app: SyncCustomApp,
        confirmed: Boolean,
        alternate: Boolean,
        isCurrent: () -> Boolean = { true },
        deliver: (Outcome) -> Unit,
    ) {
        val catalogue = result.value as? CustomAppsResult.Visible ?: return
        val tunnels = source.tunnels ?: return
        if (!lifetime.isActive || action?.isCompleted == false || app.interactive || app !in catalogue.apps) return
        _pending.value = app
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var provisional: AppTunnel? = null
            try {
                val outcome = try {
                    withTimeoutOrNull(30_000L) {
                        if (app.phoneAddress(app.port) == null) return@withTimeoutOrNull Outcome.INVALID_PATH
                        if (!confirmed && (app.port !in catalogue.managed || app.port !in tunnels.managedPorts(listOf(app.port)))) {
                            return@withTimeoutOrNull Outcome.REVIEW
                        }
                        val existing = connections.value[app]
                        if (existing != null && !existing.active()) detach(app)
                        val tunnel = connections.value[app] ?: tunnels.bind(app.port, alternate)?.also { provisional = it }
                            ?: return@withTimeoutOrNull if (alternate) Outcome.FAILED else Outcome.UNAVAILABLE
                        currentCoroutineContext().ensureActive()
                        if (!tunnel.active()) return@withTimeoutOrNull Outcome.FAILED
                        val address = app.phoneAddress(tunnel.port) ?: return@withTimeoutOrNull Outcome.INVALID_PATH
                        if (!tunnel.ready(address.takeIf { app.browser }) || !tunnel.active()) return@withTimeoutOrNull Outcome.FAILED
                        Outcome.READY
                    } ?: Outcome.FAILED
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    Outcome.FAILED
                }
                withContext(dispatchers.main) {
                    // The active bridge can change before Compose disposes its previous sheet.
                    // Leave a rejected first bind provisional so finally releases it.
                    if (!isCurrent()) return@withContext
                    val response = synchronized(this@CustomAppsSession) {
                        if (!lifetime.isActive || action?.isCancelled == true) return@withContext
                        if (outcome == Outcome.REVIEW) _result.value = catalogue.copy(managed = catalogue.managed - app.port)
                        if (outcome == Outcome.READY) {
                            val tunnel = provisional ?: connections.value[app]
                            if (tunnel == null || !tunnel.active()) return@synchronized Outcome.FAILED
                            _connections.value = connections.value + (app to tunnel)
                            provisional = null
                        }
                        outcome
                    }
                    deliver(response)
                }
            } finally {
                provisional?.let { stop(it) }
            }
        }
        action = job
        job.invokeOnCompletion {
            synchronized(this) {
                if (action === job) {
                    action = null
                    _pending.value = null
                }
            }
        }
        job.start()
    }

    fun copyAddress(app: SyncCustomApp, label: String) {
        val tunnel = connections.value[app] ?: return
        scope.launch {
            val address = app.phoneAddress(tunnel.port) ?: return@launch
            if (tunnel.active()) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(label, address))
            }
        }
    }

    @Synchronized
    fun cancel() {
        action?.cancel()
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Synchronized
    fun detach(app: SyncCustomApp) {
        val tunnel = connections.value[app] ?: return
        _connections.value = connections.value - app
        // Dispatch to IO even on close, when lifetime has already been cancelled.
        // Atomic start guarantees entry into stop's non-cancellable cleanup.
        scope.launch(start = CoroutineStart.ATOMIC) { stop(tunnel) }
    }

    private suspend fun stop(tunnel: AppTunnel) = withContext(NonCancellable + dispatchers.io) {
        // SSH shutdown can win the race and already have stopped this listener.
        try {
            tunnel.stop()
        } catch (_: Exception) {
            // No further action is possible once the forwarder is detached.
        }
    }

    @Synchronized
    fun close() {
        lifetime.cancel()
        _result.value = null
        _pending.value = null
        connections.value.keys.forEach(::detach)
    }
}
