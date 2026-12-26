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

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.connectbot.data.EntityIds
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import java.util.UUID

/** One authenticated transport. Only the opt-in survives disconnect or replacement. */
internal class CustomAppsSession(
    context: Context,
    private val source: CustomAppsSource,
    parent: CoroutineScope,
    dispatchers: CoroutineDispatchers,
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
        if (!lifetime.isActive || readJob?.isActive == true) return
        _result.value = null
        readJob = scope.launch {
            val result = source.read()
            synchronized(this@CustomAppsSession) {
                if (lifetime.isActive) _result.value = result
            }
        }
    }

    @Synchronized
    fun close() {
        lifetime.cancel()
        _result.value = null
    }
}
