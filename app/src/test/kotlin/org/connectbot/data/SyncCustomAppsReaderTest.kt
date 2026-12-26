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

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncCustomAppsReaderTest {
    private val sample = requireNotNull(javaClass.getResource("/sync/custom-0.162.0-9.json")).readText()
    private val entry = sample.substringAfter('[').substringBeforeLast(']')

    private fun read(json: String) = SyncCustomAppsReader.read(json.encodeToByteArray())

    @Test
    fun loadsSanitizedHostFixture() {
        val expected = SyncCustomApp("0123456789abcdef0123456789abcdef012", "Example service", 8080, true, false, false, "/")
        assertEquals(SyncCustomApps.Loaded(listOf(expected)), read(sample))
    }

    @Test
    fun preservesFlagsAndPathsButDiscardsScriptsAndExtensions() {
        val web = entry.replace("\"autoOpen\": false", "\"autoOpen\": true")
            .replace("8080/", "8080/lab/a%20b")
            .replace("\"scriptContent\": \"\"", "\"scriptContent\": \"secret\", \"extra\": [{\"n\": 2}]")
        val terminal = entry.replace("01234", "98765").replace("8080", "8000")
            .replace("\"interactive\": false", "\"interactive\": true").replace("\"shown\": true", "\"shown\": false")
        val apps = (read("[$web,$terminal]") as SyncCustomApps.Loaded).apps
        assertEquals("/lab/a%20b", apps.first().path)
        assertEquals(true, apps.first().autoOpen)
        assertEquals(true, apps.last().interactive)
        assertFalse(apps.last().shown)
        assertFalse(apps.toString().contains("secret"))
    }

    @Test
    fun distinguishesEmptyUnsupportedMalformedAndOversize() {
        assertEquals(SyncCustomApps.Loaded(emptyList()), read("[]"))
        assertEquals(SyncCustomApps.Unsupported, read("""{"version": 2, "apps": []}"""))
        listOf("", "[", "{", "[{}]", "[] []", sample.replace("true", "\"true\""), sample.replace("\"shown\"", "\"hidden\"")).forEach {
            assertEquals(SyncCustomApps.Invalid, read(it))
        }
        assertEquals(SyncCustomApps.Invalid, SyncCustomAppsReader.read(byteArrayOf(-1)))
        assertEquals(SyncCustomApps.TooLarge, SyncCustomAppsReader.read(ByteArray(SyncCustomAppsReader.MAX_BYTES + 1)))
    }

    @Test
    fun supportsRootAndPortBoundariesWithoutInferringLaunchMode() {
        val withoutUrl = sample.replace("\"url\": \"http://localhost:8080/\",", "")
        for (port in listOf(1, 65535)) {
            val app = (read(withoutUrl.replace("8080", port.toString())) as SyncCustomApps.Loaded).apps.single()
            assertEquals(port, app.port)
            assertEquals("/", app.path)
            assertFalse(app.autoOpen)
            assertFalse(app.interactive)
        }
    }

    @Test
    fun rejectsAmbiguousIdentityOrPort() {
        val otherId = entry.replace("01234", "98765")
        assertEquals(SyncCustomApps.Invalid, read("[$entry,$otherId]"))
        assertEquals(SyncCustomApps.Invalid, read("[$entry,${entry.replace("8080", "8000")}]"))
        assertEquals(SyncCustomApps.Invalid, read(sample.replace("\"port\":", "\"port\": \"1\", \"port\":")))
        assertEquals(SyncCustomApps.Invalid, read(sample.replace("\"8080\"", "8080")))
        for (bad in listOf("0", "65536", "-1", "+80", "80 ", "80;echo", "99999999999")) {
            assertEquals(SyncCustomApps.Invalid, read(sample.replace("8080", bad)))
        }
    }

    @Test
    fun neverAcceptsAnotherOriginOrAmbiguousPath() {
        for (bad in listOf("file:///a", "http://localhost:9/", "http://user@localhost:8080/", "//other", "http://other:8080/")) {
            assertEquals(SyncCustomApps.Invalid, read(sample.replace("http://localhost:8080/", bad)))
        }
        for (path in listOf("//other", "/%2fother", "/%5cother", "/%0A", "/?token=secret", "/#fragment")) {
            assertEquals(SyncCustomApps.Invalid, read(sample.replace("8080/", "8080$path")))
        }
    }
}
