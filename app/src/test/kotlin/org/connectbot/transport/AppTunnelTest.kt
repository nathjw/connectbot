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

import kotlinx.coroutines.runBlocking
import org.connectbot.data.SyncCustomApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class AppTunnelTest {
    private val web = SyncCustomApp("1", "Service", 8123, true, true, false, "/nested/a%20b/")

    @Test
    fun onlyExplicitBrowserModeUsesAValidatedPathAndActualPort() {
        assertEquals("http://127.0.0.1:49275/nested/a%20b/", web.phoneAddress(49275))
        assertEquals("http://127.0.0.1:8123/", web.copy(path = "").phoneAddress(8123))
        assertEquals("127.0.0.1:8123", web.copy(autoOpen = false).phoneAddress(8123))
        assertFalse(web.copy(autoOpen = false, path = "/").browser)
        assertFalse(web.copy(interactive = true).browser)
        assertNull(web.phoneAddress(0))
        for (path in listOf(
            "https://other", "file:a", "//other", "/a//b", "/%2Fother", "/%252fother",
            "/%5c", "/?token=secret", "/#a", "/../a", "/x/%2e./a", "/\r\n", "/%00", "/\\other", "/%",
        )) {
            assertNull(web.copy(path = path).phoneAddress(8123))
        }
    }

    @Test
    fun acceptAloneOrAServiceErrorCannotLaunchBrowser() {
        fun ready(response: String): Boolean {
            ServerSocket(0, 1, InetAddress.getByName(APP_LOOPBACK)).use { server ->
                val responder = thread {
                    server.accept().use { socket ->
                        socket.getInputStream().bufferedReader().readLine()
                        socket.getOutputStream().write(response.encodeToByteArray())
                    }
                }
                val ready = runBlocking { checkHttp(requireNotNull(web.phoneAddress(server.localPort))) }
                responder.join()
                return ready
            }
        }
        assertFalse(ready(""))
        assertFalse(ready("Not HTTP at all\r\n"))
        assertFalse(ready("HTTP/1.1 503 Unavailable\r\n\r\n"))
        assertTrue(ready("HTTP/1.1 401 Unauthorized\r\n\r\n"))
        assertTrue(ready("HTTP/1.1 200 OK\r\n\r\n"))
    }
}
