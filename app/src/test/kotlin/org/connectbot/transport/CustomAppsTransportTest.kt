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

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.connectbot.data.SyncCustomAppsReader
import org.connectbot.data.entity.Host
import org.connectbot.sshlib.SessionExit
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshSession
import org.connectbot.transport.CustomAppsResult.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import java.io.IOException
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CustomAppsTransportTest {
    private val client = mock(SshClient::class.java)
    private val session = mock(SshSession::class.java)
    private val sample = requireNotNull(javaClass.getResource("/sync/custom-0.162.0-9.json")).readText()

    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun commandUsesQuotedShScriptWithRemoteXdgOrHome() {
        val home = files.newFolder("account home")
        val xdg = files.newFolder("owner's config with spaces")
        val relative = "NVIDIA/Sync/config/custom.json"
        home.resolve(".config/$relative").apply {
            parentFile!!.mkdirs()
            writeText(sample)
        }
        xdg.resolve(relative).apply {
            parentFile!!.mkdirs()
            writeText("[]")
        }

        // Parse the exec request as the login shell would, then execute its exact argv.
        val command = """set -- $customAppsCommand
            |[ "${'$'}#" = 3 ] && [ "${'$'}1" = sh ] && [ "${'$'}2" = -c ] || exit 1
            |exec "${'$'}@"
        """.trimMargin()
        for (base in listOf(null, "", xdg.absolutePath)) {
            val builder = ProcessBuilder("sh", "-c", command)
            builder.environment()["HOME"] = home.absolutePath
            if (base == null) builder.environment().remove("XDG_CONFIG_HOME") else builder.environment()["XDG_CONFIG_HOME"] = base
            val process = builder.start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.waitFor())
            assertEquals(if (base.isNullOrEmpty()) sample else "[]", output)
        }
    }

    private suspend fun prepare(stdout: Channel<ByteArray>, status: Long = 0L) {
        `when`(client.openSession()).thenReturn(session)
        `when`(session.requestExec(customAppsCommand)).thenReturn(true)
        `when`(session.stdout).thenReturn(stdout)
        `when`(session.stderr).thenReturn(Channel<ByteArray>().apply { close() })
        `when`(session.exitInfo).thenReturn(CompletableDeferred(SessionExit.Status(status)))
    }

    private fun packets(vararg data: ByteArray) = Channel<ByteArray>(Channel.UNLIMITED).apply {
        data.forEach { trySend(it) }
        close()
    }

    private fun SSH.field(name: String, value: Any) {
        SSH::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(this@field, value)
        }
    }

    private fun SSH.authenticateForTest() {
        host = Host(username = "dev", hostname = "destination", jumpHostId = UUID.randomUUID())
        field("client", client)
        field("authenticated", true)
        field("sessionOpen", true)
    }

    @Test
    fun jumpDestinationUsesOnlyOneExecAndNeedsNoScriptOrHelper() = runTest {
        val jump = mock(SshClient::class.java)
        val ssh = SSH().apply {
            authenticateForTest()
            field("jumpClients", mutableListOf(jump))
        }
        val source = checkNotNull(ssh.customAppsSource())
        assertEquals("destination", source.host.hostname)
        val stdout = Channel<ByteArray>()
        val stderr = Channel<ByteArray>()
        prepare(stdout)
        `when`(session.stderr).thenReturn(stderr)
        launch {
            repeat(20) { stderr.send(ByteArray(16384)) }
            stderr.close()
            sample.chunked(12).forEach { stdout.send(it.encodeToByteArray()) }
            stdout.close()
        }
        val result = source.read() as CustomAppsResult.Visible
        assertEquals("Example service", result.apps.single().name)
        verifyNoInteractions(jump)
        verify(client).openSession()
        verify(session).requestExec(customAppsCommand)
        verify(session).stdout
        verify(session).stderr
        verify(session).exitInfo
        verify(session).close()
        verifyNoMoreInteractions(client, session)
    }

    @Test
    fun excludesBootstrapConnectionsAndSessionsWithoutAShell() {
        assertNull(Mosh().apply { authenticateForTest() }.customAppsSource())
        val ssh = SSH().apply { authenticateForTest() }
        ssh.field("authenticated", false)
        assertNull(ssh.customAppsSource())
        ssh.field("authenticated", true)
        ssh.field("sessionOpen", false)
        assertNull(ssh.customAppsSource())
        verifyNoInteractions(client)
    }

    @Test
    fun discardsResponseAfterClientReplacement() = runTest {
        val ssh = SSH().apply { authenticateForTest() }
        val source = checkNotNull(ssh.customAppsSource())
        val stdout = Channel<ByteArray>()
        prepare(stdout)
        launch {
            ssh.field("client", mock(SshClient::class.java))
            stdout.send(sample.encodeToByteArray())
            stdout.close()
        }
        assertEquals(Problem.FAILED, source.read())
        verify(session).close()
    }

    @Test
    fun cataloguesReflectEditsAndPreserveShownOrder() = runTest {
        suspend fun read(text: String, code: Long = 0): CustomAppsResult {
            prepare(packets(text.encodeToByteArray()), code)
            return client.readCustomApps()
        }
        assertEquals(Problem.ABSENT, read("", 40))
        assertEquals(Problem.DENIED, read("", 41))
        assertEquals(Problem.FAILED, read(sample, 127))
        assertEquals(Problem.EMPTY, read("[]"))
        assertEquals(Problem.UNSUPPORTED, read("{}"))
        assertEquals(Problem.MALFORMED, read("["))
        val hidden = sample.replace("\"shown\": true", "\"shown\": false")
        assertEquals(Problem.HIDDEN, read(hidden))
        val other = sample.substringAfter('[').substringBeforeLast(']').replace("01234", "98765")
        val updated = hidden.substringBeforeLast(']') + "," + other.replace("8080", "9900") + "," +
            other.replace("98765", "55555").replace("8080", "2222") + "]"
        assertEquals(listOf(9900, 2222), (read(updated) as CustomAppsResult.Visible).apps.map { it.port })
    }

    @Test
    fun rejectsOverflowBeforeWaitingForEofOrStatus() = runTest {
        val stdout = Channel<ByteArray>(2)
        stdout.send(ByteArray(SyncCustomAppsReader.MAX_BYTES))
        stdout.send(byteArrayOf(0))
        prepare(stdout)
        `when`(session.stderr).thenReturn(Channel())
        assertEquals(Problem.TOO_LARGE, client.readCustomApps())
        assertEquals(0L, testScheduler.currentTime)
        verify(session).close()
    }

    @Test
    fun rejectedAndFailedRequestsDoNotAffectTheClient() = runTest {
        `when`(client.openSession()).thenReturn(null, session, session)
        `when`(session.requestExec(customAppsCommand)).thenReturn(false).thenAnswer { throw IOException("private") }
        assertEquals(Problem.REJECTED, client.readCustomApps())
        assertEquals(Problem.REJECTED, client.readCustomApps())
        assertEquals(Problem.FAILED, client.readCustomApps())
        verify(session, org.mockito.Mockito.times(2)).close()
    }

    @Test
    fun noEofTimesOutAndClosesChannel() = runTest {
        prepare(Channel())
        assertEquals(Problem.TIMEOUT, client.readCustomApps())
        assertTrue(testScheduler.currentTime in 1..10_000L)
        verify(session).close()
    }
}
