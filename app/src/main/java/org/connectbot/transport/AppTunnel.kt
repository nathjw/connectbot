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

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.connectbot.data.SyncCustomApp
import org.connectbot.sshlib.SshClient
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlin.coroutines.resume

internal const val APP_LOOPBACK = "127.0.0.1"

internal class AppTunnelSource(
    val managedPorts: suspend (List<Int>) -> Set<Int>,
    val bind: suspend (Int, Boolean) -> AppTunnel?,
)

internal class AppTunnel(
    val port: Int,
    val active: () -> Boolean,
    val ready: suspend (String?) -> Boolean,
    val stop: suspend () -> Unit,
)

// Only Sync's explicit browser setting selects HTTP. Never treat "/" as a type hint.
internal val SyncCustomApp.browser: Boolean get() = autoOpen && !interactive

internal fun SyncCustomApp.phoneAddress(localPort: Int): String? {
    if (localPort !in 1..65535) return null
    val address = "$APP_LOOPBACK:$localPort"
    if (!browser) return address
    val raw = path.ifEmpty { "/" }
    if (raw.length > 8192 || !raw.startsWith('/') || "//" in raw || encodedDelimiter.containsMatchIn(raw)) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.rawPath != raw || uri.rawAuthority != null || uri.scheme != null ||
        uri.path.any { it.isISOControl() || it == '\\' } || uri.path.split('/').any { it == "." || it == ".." }
    ) {
        return null
    }
    return "http://$address${uri.toASCIIString()}"
}

private val encodedDelimiter = Regex("%(?:2f|5c|25|3f|23)", RegexOption.IGNORE_CASE)

// Channel-open confirmation proves remote TCP reachability even for protocols
// that send nothing before the client speaks. Never write HTTP to a generic port.
internal suspend fun SshClient.checkEndpoint(remotePort: Int, url: String?): Boolean {
    if (url != null) return checkHttp(url)
    val channel = openDirectTcpipTransport(APP_LOOPBACK, remotePort)?.create() ?: return false
    withContext(NonCancellable) { channel.close() }
    return true
}

// Probe the actual listener without redirects, cookies, proxies or URL logging.
// Runs on the session IO dispatcher. Cancellation closes a blocked socket.
internal suspend fun checkHttp(url: String): Boolean = suspendCancellableCoroutine { continuation ->
    val uri = URI(url)
    val socket = Socket()
    continuation.invokeOnCancellation { socket.close() }
    val ready = runCatching {
        socket.use {
            it.connect(InetSocketAddress(APP_LOOPBACK, uri.port), 3000)
            it.soTimeout = 5000
            val request = "HEAD ${uri.rawPath} HTTP/1.1\r\nHost: ${uri.rawAuthority}\r\nConnection: close\r\n\r\n"
            it.getOutputStream().write(request.encodeToByteArray())
            val prefix = ByteArray(13)
            DataInputStream(it.getInputStream()).readFully(prefix)
            Regex("HTTP/1\\.[01] (?:[23][0-9]{2}|401|403|405) ").matches(prefix.decodeToString())
        }
    }.getOrDefault(false)
    continuation.resume(ready)
}

// Read-only Linux metadata. The Sync wrapper keeps its locked record on fd 9.
// Require a unique IPv4 listener whose inode belongs to that live process group.
// Only decimal port numbers enter this query. No helper or app script is invoked.
internal fun ownershipQuery(ports: List<Int>): String {
    require(ports.isNotEmpty() && ports.all { it in 1..65535 })
    return $$"""
        sh -c '
        set -f
        base="${XDG_CONFIG_HOME:-$HOME/.config}/NVIDIA/Sync"
        [ -f "$base/bin/nvsync-managed-port.sh" ] || exit 0
        for port in $${ports.joinToString(" ")}; do
            record="$base/session/ports/port-$port.pgid"
            [ -f "$base/bin/scripts/port-$port.bash" ] && [ -f "$record" ] || continue
            group=$(head -c 16 < "$record")
            case "$group" in ""|0*|*[!0-9]*) continue;; esac
            [ "$record" -ef "/proc/$group/fd/9" ] || continue
            grep -Eq "^lock:.*FLOCK +ADVISORY +WRITE " "/proc/$group/fdinfo/9" || continue
            hex=$(printf "%04X" "$port")
            inode=
            while read -r slot addr peer state queues timer retries uid timeout number rest; do
                [ "$state" = 0A ] || continue
                case "$addr" in 0100007F:$hex|00000000:$hex)
                    if [ -n "$inode" ]; then inode=; break; fi
                    inode=$number;;
                esac
            done < /proc/net/tcp
            [ -n "$inode" ] || continue
            ps -eo pid=,pgid= | while read -r pid pgid; do
                [ "$pgid" = "$group" ] || continue
                set +f
                if readlink /proc/"$pid"/fd/* | grep -Fxq "socket:[$inode]"; then
                    echo "$port"
                    break
                fi
            done
            true
        done
        '
    """.trimIndent()
}
