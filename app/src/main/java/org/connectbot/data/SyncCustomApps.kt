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

package org.connectbot.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest

/** Metadata only. A catalogue entry does not prove a script is installed or running. */
internal data class SyncCustomApp(
    val id: String,
    val name: String,
    val port: Int,
    val shown: Boolean,
    val autoOpen: Boolean,
    val interactive: Boolean,
    val path: String,
    val scriptDigest: String? = null,
)

internal sealed interface SyncCustomApps {
    data class Loaded(val apps: List<SyncCustomApp>) : SyncCustomApps
    data object Invalid : SyncCustomApps
    data object Unsupported : SyncCustomApps
    data object TooLarge : SyncCustomApps
}

/** Read NVIDIA Sync config/custom.json. The SSH reader must also cap bytes before buffering. */
internal object SyncCustomAppsReader {
    const val MAX_BYTES = 1024 * 1024
    private const val MAX_APPS = 1024

    fun read(bytes: ByteArray): SyncCustomApps {
        if (bytes.size > MAX_BYTES) return SyncCustomApps.TooLarge
        // Never propagate parser errors, which may quote scripts or credentials.
        return try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            JsonReader(StringReader(text)).use { reader ->
                if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    require(reader.peek() == JsonToken.END_DOCUMENT)
                    return SyncCustomApps.Unsupported
                }
                reader.beginArray()
                val ids = mutableSetOf<String>()
                val ports = mutableSetOf<Int>()
                val apps = mutableListOf<SyncCustomApp>()
                while (reader.hasNext()) {
                    if (apps.size >= MAX_APPS) return SyncCustomApps.TooLarge
                    val app = reader.readApp()
                    require(ids.add(app.id) && ports.add(app.port))
                    apps.add(app)
                }
                reader.endArray()
                require(reader.peek() == JsonToken.END_DOCUMENT)
                SyncCustomApps.Loaded(apps)
            }
        } catch (_: IOException) {
            SyncCustomApps.Invalid
        } catch (_: IllegalStateException) {
            SyncCustomApps.Invalid
        } catch (_: IllegalArgumentException) {
            SyncCustomApps.Invalid
        } catch (_: URISyntaxException) {
            SyncCustomApps.Invalid
        }
    }

    private fun JsonReader.readApp(): SyncCustomApp {
        val fields = mutableSetOf<String>()
        var id: String? = null
        var name: String? = null
        var port: Int? = null
        var shown: Boolean? = null
        var autoOpen: Boolean? = null
        var interactive: Boolean? = null
        var url = ""
        var scriptDigest: String? = null
        beginObject()
        while (hasNext()) {
            val field = nextName()
            require(fields.add(field))
            when (field) {
                "id" -> id = stringField().also { require(it.isNotBlank()) }

                "name" -> name = stringField().also { require(it.isNotBlank()) }

                "port" -> {
                    val digits = stringField()
                    require(digits.length in 1..5 && digits.all { it in '0'..'9' })
                    port = digits.toInt().also { require(it in 1..65535) }
                }

                "shown" -> shown = nextBoolean()

                "autoOpen" -> autoOpen = nextBoolean()

                "interactive" -> interactive = nextBoolean()

                "url" -> url = stringField()

                // Compare deployment bytes without retaining a script or interpolating it into exec.
                "scriptContent" -> if (peek() == JsonToken.STRING) {
                    scriptDigest = nextString().takeIf { it.isNotBlank() }?.encodeToByteArray()?.sha256()
                } else {
                    skipValue()
                }

                else -> skipValue()
            }
        }
        endObject()
        return SyncCustomApp(
            id = requireNotNull(id),
            name = requireNotNull(name),
            port = requireNotNull(port),
            shown = requireNotNull(shown),
            autoOpen = requireNotNull(autoOpen),
            interactive = requireNotNull(interactive),
            path = localPath(url, port),
            scriptDigest = scriptDigest,
        )
    }

    private fun JsonReader.stringField(): String {
        require(peek() == JsonToken.STRING)
        return nextString().also { value -> require(value.none { it.isISOControl() }) }
    }

    // Only the path is portable. The phone must use its own bound loopback port.
    private fun localPath(url: String, port: Int): String {
        if (url.isEmpty()) return "/"
        val uri = URI(url)
        require(uri.scheme == "http" && uri.rawAuthority in setOf("localhost:$port", "127.0.0.1:$port"))
        require(uri.rawQuery == null && uri.rawFragment == null)
        val path = uri.path
        require(!path.startsWith("//") && path.none { it == '\\' || it.isISOControl() })
        return uri.rawPath.ifEmpty { "/" }
    }
}

internal fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).toHexString()
