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

package org.connectbot.transport

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.SyncCustomApps
import org.connectbot.data.SyncCustomAppsReader
import org.connectbot.data.entity.Host
import org.connectbot.data.sha256
import org.connectbot.sshlib.SessionExit
import org.connectbot.sshlib.SshClient
import java.io.ByteArrayOutputStream

internal sealed interface CustomAppsResult {
    data class Visible(
        val apps: List<SyncCustomApp>,
        val managed: Set<Int> = emptySet(),
        val revision: String? = null,
    ) : CustomAppsResult
    enum class Problem : CustomAppsResult {
        EMPTY,
        HIDDEN,
        ABSENT,
        DENIED,
        MALFORMED,
        UNSUPPORTED,
        TOO_LARGE,
        REJECTED,
        TIMEOUT,
        FAILED,
    }
}

internal class CustomAppsSource(
    val host: Host,
    val tunnels: AppTunnelSource? = null,
    val processes: ManagedApps? = null,
    val read: suspend () -> CustomAppsResult,
)

// Only constants go into exec. Check search permission on parent directories so an
// inaccessible Sync directory isn't reported as an unconfigured account.
// Keep POSIX syntax inside a single argument even when the login shell is fish.
internal val customAppsCommand = """
    sh -c '
    base="${'$'}{XDG_CONFIG_HOME:-${'$'}HOME/.config}"
    dir="${'$'}base/NVIDIA/Sync/config"
    for parent in "${'$'}base" "${'$'}base/NVIDIA" "${'$'}base/NVIDIA/Sync" "${'$'}dir"; do
        if [ -d "${'$'}parent" ] && [ ! -x "${'$'}parent" ]; then exit 41; fi
    done
    file="${'$'}dir/custom.json"
    [ -e "${'$'}file" ] || exit 40
    [ -f "${'$'}file" ] && [ -r "${'$'}file" ] || exit 41
    head -c ${SyncCustomAppsReader.MAX_BYTES + 1} < "${'$'}file"
    '
""".trimIndent()

internal suspend fun SshClient.readCustomApps(): CustomAppsResult = readMetadata(
    customAppsCommand,
    10_000L,
    SyncCustomAppsReader.MAX_BYTES,
    failure = { it },
) { status, bytes ->
    when (status) {
        0L -> parseCatalogue(bytes.toByteArray())
        40L -> CustomAppsResult.Problem.ABSENT
        41L -> CustomAppsResult.Problem.DENIED
        else -> CustomAppsResult.Problem.FAILED
    }
}

internal suspend fun SshClient.managedPorts(ports: List<Int>): Set<Int> {
    if (ports.isEmpty()) return emptySet()
    return readMetadata(ownershipQuery(ports), 4000L, 6144, failure = { emptySet() }) { status, bytes ->
        if (status != 0L) emptySet() else bytes.toString("UTF-8").lineSequence().mapNotNull { it.toIntOrNull() }.toSet().intersect(ports.toSet())
    }
}

internal suspend fun <T> SshClient.readMetadata(
    command: String,
    timeoutMs: Long,
    limit: Int,
    failure: (CustomAppsResult.Problem) -> T,
    parse: (Long?, ByteArrayOutputStream) -> T,
): T = try {
    withTimeoutOrNull(timeoutMs) {
        val channel = openSession() ?: return@withTimeoutOrNull failure(CustomAppsResult.Problem.REJECTED)
        channel.use {
            if (!channel.requestExec(command)) return@use failure(CustomAppsResult.Problem.REJECTED)
            coroutineScope {
                // Both streams share the channel window. Discard diagnostics, which can contain secrets.
                val drain = launch {
                    for (ignored in channel.stderr) currentCoroutineContext().ensureActive()
                }
                val bytes = ByteArrayOutputStream()
                for (chunk in channel.stdout) {
                    currentCoroutineContext().ensureActive()
                    if (chunk.size > limit - bytes.size()) {
                        drain.cancel()
                        return@coroutineScope failure(CustomAppsResult.Problem.TOO_LARGE)
                    }
                    bytes.write(chunk)
                }
                parse((channel.exitInfo.await() as? SessionExit.Status)?.code, bytes)
            }
        }
    } ?: failure(CustomAppsResult.Problem.TIMEOUT)
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    failure(CustomAppsResult.Problem.FAILED)
}

private fun parseCatalogue(bytes: ByteArray): CustomAppsResult = when (val result = SyncCustomAppsReader.read(bytes)) {
    SyncCustomApps.Invalid -> CustomAppsResult.Problem.MALFORMED

    SyncCustomApps.Unsupported -> CustomAppsResult.Problem.UNSUPPORTED

    SyncCustomApps.TooLarge -> CustomAppsResult.Problem.TOO_LARGE

    is SyncCustomApps.Loaded -> {
        val visible = result.apps.filter { it.shown }
        when {
            result.apps.isEmpty() -> CustomAppsResult.Problem.EMPTY
            visible.isEmpty() -> CustomAppsResult.Problem.HIDDEN
            else -> CustomAppsResult.Visible(visible, revision = bytes.sha256())
        }
    }
}
