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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.data.EntityIds
import org.connectbot.data.SyncCustomApp
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.transport.AppProcess
import org.connectbot.transport.AppTunnel
import org.connectbot.transport.Claim
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import org.connectbot.transport.StartResult
import org.connectbot.transport.browser
import org.connectbot.transport.phoneAddress
import java.util.UUID

/** One authenticated transport. Only the landing preference survives disconnect or replacement. */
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
    private var foreground: Foreground? = null
    private class Foreground(val isCurrent: () -> Boolean, val deliver: (Outcome) -> Unit)

    init {
        if (saved) {
            scope.launch {
                // Separate from backed-up/default preferences and repository sync.
                preferences = context.getSharedPreferences("custom_apps", Context.MODE_PRIVATE)
                _loadOnConnect.value = preferences.getBoolean(key, true)
            }
        }
    }

    // Only a console the user actually visits should probe its SSH destination.
    // Leaving the screen cancels this wait, not the session's shared catalogue read.
    suspend fun discover(): Boolean {
        if (saved && !loadOnConnect.filterNotNull().first()) return false
        open()
        return result.filterNotNull().first() is CustomAppsResult.Visible
    }

    fun setLoadOnConnect(enabled: Boolean) {
        if (!lifetime.isActive || _loadOnConnect.value == null) return
        // Preferences have already loaded on IO. apply() persists the change asynchronously.
        preferences.edit { putBoolean(key, enabled) }
        _loadOnConnect.value = enabled
    }

    @Synchronized
    fun open() {
        if (readJob == null) refresh()
    }

    // Only the owning session knows launch IDs. An unacknowledged launch stays
    // outstanding until we observe its exit, a verified stop or a disconnect.
    private data class Attempt(val id: UUID, val acknowledgedStop: Claim? = null)
    private val launches = mutableMapOf<SyncCustomApp, Attempt>()
    private val _processes = MutableStateFlow<Map<SyncCustomApp, AppProcess>>(emptyMap())
    val processes = _processes.asStateFlow()
    private val _change = MutableStateFlow<Change?>(null)
    val change = _change.asStateFlow()
    data class Change(val before: SyncCustomApp, val after: SyncCustomApp?)

    fun acknowledgeChange() {
        _change.value = null
    }

    private suspend fun inspect(app: SyncCustomApp): AppProcess {
        val remote = source.processes ?: return AppProcess.Unsupported
        val attempt = launches[app]
        if (attempt?.acknowledgedStop != null) {
            // A lost post-stop read is recoverable on Check again or refresh.
            // Never resend Stop, or detach on an inconclusive observation.
            if (remote.inspect(app, null) != AppProcess.Stopped) return AppProcess.Uncertain
            launches.remove(app)
            detach(app)
            return AppProcess.Stopped
        }
        val state = remote.inspect(app, attempt?.id)
        if (attempt != null && (state == AppProcess.Stopped || state == AppProcess.Unsupported)) return AppProcess.Uncertain
        return state
    }

    private suspend fun load(catalogue: CustomAppsResult) {
        val apps = (catalogue as? CustomAppsResult.Visible)?.apps.orEmpty().filterNot { it.interactive }
        val managed = if (apps.isEmpty()) emptySet() else source.tunnels?.managedPorts?.invoke(apps.map { it.port }).orEmpty()
        val states = mutableMapOf<SyncCustomApp, AppProcess>()
        if (source.processes != null) {
            // Discovery must stay usable on slow links and very large catalogues.
            // Unvisited entries keep Check again, which probes just that app.
            val eligible = apps.filter { it.scriptDigest != null }
            for (app in eligible) states[app] = AppProcess.Uncertain
            withTimeoutOrNull(5000L) {
                for (app in eligible) states[app] = inspect(app)
            }
        }
        synchronized(this) {
            if (!lifetime.isActive) return
            _processes.value = states
            _result.value = if (catalogue is CustomAppsResult.Visible) catalogue.copy(managed = managed) else catalogue
        }
    }

    @Synchronized
    fun refresh() {
        if (!lifetime.isActive || readJob?.isActive == true || action?.isCompleted == false) return
        _result.value = null
        readJob = scope.launch { load(source.read()) }
    }

    private suspend fun fresh(app: SyncCustomApp): CustomAppsResult.Visible? {
        val now = source.read()
        val updated = (now as? CustomAppsResult.Visible)?.apps?.find { it.id == app.id }
        if (updated == app) return now
        synchronized(this) {
            if (!lifetime.isActive) return null
            _result.value = now
            _processes.value = emptyMap()
            if (now is CustomAppsResult.Visible || now == CustomAppsResult.Problem.HIDDEN || now == CustomAppsResult.Problem.EMPTY) {
                _change.value = Change(app, updated)
            }
        }
        load(now)
        return null
    }

    enum class Outcome { READY, REVIEW, UNAVAILABLE, FAILED, INVALID_PATH, UPDATED, START_REFUSED, STOP_FAILED }

    sealed interface Request {
        data object Connect : Request
        data object Start : Request
        data object Check : Request
        data class Stop(val claim: Claim) : Request
    }

    private val _request = MutableStateFlow<Request?>(null)
    val request = _request.asStateFlow()

    private fun report(app: SyncCustomApp, state: AppProcess) {
        synchronized(this) {
            if (lifetime.isActive) _processes.value = processes.value + (app to state)
        }
    }

    private suspend fun manage(app: SyncCustomApp, revision: String, request: Request): Outcome? {
        val remote = source.processes ?: return Outcome.UPDATED
        var state = inspect(app)
        report(app, state)
        if (request is Request.Stop) {
            val attempt = launches[app] ?: return Outcome.STOP_FAILED
            if ((state as? AppProcess.Running)?.claim != request.claim || attempt.id != request.claim.launch) return Outcome.STOP_FAILED
            report(app, AppProcess.Uncertain)
            if (!remote.stop(app, revision, request.claim)) return Outcome.STOP_FAILED
            launches[app] = attempt.copy(acknowledgedStop = request.claim)
            val after = inspect(app)
            report(app, after)
            return if (after == AppProcess.Stopped) Outcome.UPDATED else Outcome.STOP_FAILED
        }
        if (request == Request.Start && (state == AppProcess.Stopped || state is AppProcess.Exited)) {
            val id = UUID.randomUUID()
            val previous = launches.put(app, Attempt(id))
            report(app, AppProcess.Uncertain)
            if (remote.start(app, revision, id, previous?.id) == StartResult.REFUSED) {
                // Only a definite refusal before invocation can roll back the ID.
                if (previous == null) launches.remove(app) else launches[app] = previous
                report(app, inspect(app))
                return Outcome.START_REFUSED
            }
            state = inspect(app)
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            report(app, state)
            when (state) {
                is AppProcess.Running -> {
                    if (app.browser && state.listening) return null
                    if (!app.browser || state.claim == null) return Outcome.UPDATED
                }

                AppProcess.Uncertain -> if (launches[app] == null || request == Request.Check) return Outcome.UPDATED

                else -> return Outcome.UPDATED
            }
            delay(1000)
            state = inspect(app)
        }
    }

    // Recheck the same wrapper after HTTP readiness. A desktop restart can
    // replace both the lease and listener while the tunnel is being probed.
    private suspend fun sameListener(app: SyncCustomApp): Boolean {
        val before = processes.value[app] as? AppProcess.Running ?: return false
        val after = inspect(app)
        report(app, after)
        return before.listening && before == after
    }

    // The screen owns browser handoff only. A cancelled wait never sends Stop.
    @Synchronized
    fun connect(
        app: SyncCustomApp,
        confirmed: Boolean,
        alternate: Boolean,
        isCurrent: () -> Boolean = { true },
        request: Request = Request.Connect,
        deliver: (Outcome) -> Unit,
    ) {
        val catalogue = result.value as? CustomAppsResult.Visible ?: return
        val tunnels = source.tunnels ?: return
        if (!lifetime.isActive || action?.isCompleted == false || change.value != null || app.interactive || app !in catalogue.apps) return
        val previous = processes.value[app]
        when (request) {
            Request.Start -> if (previous != AppProcess.Stopped && previous !is AppProcess.Exited) return
            is Request.Stop -> if ((previous as? AppProcess.Running)?.claim != request.claim) return
            else -> Unit
        }
        foreground = Foreground(isCurrent, deliver)
        _request.value = request
        _pending.value = app
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var provisional: AppTunnel? = null
            try {
                val outcome = try {
                    withTimeoutOrNull(30_000L) {
                        val current = fresh(app) ?: return@withTimeoutOrNull Outcome.UPDATED
                        if (request !is Request.Stop && app.phoneAddress(app.port) == null) return@withTimeoutOrNull Outcome.INVALID_PATH
                        val managing = request != Request.Connect
                        if (managing) {
                            val revision = current.revision ?: return@withTimeoutOrNull Outcome.UPDATED
                            val done = manage(app, revision, request)
                            if (fresh(app) == null) return@withTimeoutOrNull Outcome.UPDATED
                            if (done != null) return@withTimeoutOrNull done
                        }
                        if (!confirmed && ((!managing && app.port !in catalogue.managed) || app.port !in tunnels.managedPorts(listOf(app.port)))) {
                            return@withTimeoutOrNull Outcome.REVIEW
                        }
                        val existing = connections.value[app]
                        if (existing != null && !existing.active()) detach(app)
                        val tunnel = connections.value[app] ?: tunnels.bind(app.port, alternate)?.also { provisional = it }
                            ?: return@withTimeoutOrNull if (alternate) Outcome.FAILED else Outcome.UNAVAILABLE
                        currentCoroutineContext().ensureActive()
                        val address = app.phoneAddress(tunnel.port) ?: return@withTimeoutOrNull Outcome.INVALID_PATH
                        while (tunnel.active() && !tunnel.ready(address.takeIf { app.browser })) {
                            if (!managing) return@withTimeoutOrNull Outcome.FAILED
                            delay(1000)
                            if (app.port !in tunnels.managedPorts(listOf(app.port))) return@withTimeoutOrNull Outcome.REVIEW
                        }
                        if (!tunnel.active()) return@withTimeoutOrNull Outcome.FAILED
                        if (fresh(app) == null) return@withTimeoutOrNull Outcome.UPDATED
                        if (managing && !sameListener(app)) return@withTimeoutOrNull Outcome.UPDATED
                        if (!confirmed && app.port !in tunnels.managedPorts(listOf(app.port))) return@withTimeoutOrNull Outcome.REVIEW
                        Outcome.READY
                    } ?: Outcome.FAILED
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    Outcome.FAILED
                }
                // Close a provisional listener before offering a reviewed connection.
                // An existing tunnel still belongs to the session.
                if (outcome == Outcome.REVIEW) {
                    provisional?.let {
                        provisional = null
                        stop(it)
                    }
                }
                // Readiness failure describes the endpoint. Only inspection or a
                // pending mutation can invalidate the last verified process claim.
                withContext(dispatchers.main) {
                    val ui = synchronized(this@CustomAppsSession) { foreground } ?: return@withContext
                    if (!ui.isCurrent()) return@withContext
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
                    ui.deliver(response)
                }
            } finally {
                provisional?.let { stop(it) }
            }
        }
        action = job
        job.invokeOnCompletion {
            synchronized(this) {
                if (action === job) {
                    foreground = null
                    action = null
                    _pending.value = null
                    _request.value = null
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
        foreground = null
        // Finish verification after a confirmed stop even if the user returns
        // to the terminal. Disconnect still cancels the whole session.
        if (request.value !is Request.Stop) action?.cancel()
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
        foreground = null
        lifetime.cancel()
        _change.value = null
        _request.value = null
        _processes.value = emptyMap()
        _result.value = null
        _pending.value = null
        connections.value.keys.forEach(::detach)
    }
}
