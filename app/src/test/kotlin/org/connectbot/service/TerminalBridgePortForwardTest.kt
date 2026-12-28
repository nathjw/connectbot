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

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.connectbot.data.entity.Host
import org.connectbot.data.entity.PortForward
import org.connectbot.data.entity.Profile
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.sshlib.PortForwarder
import org.connectbot.sshlib.SessionExit
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshSession
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportFactory
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.Local
import org.connectbot.transport.SSH
import org.connectbot.transport.Telnet
import org.connectbot.transport.customAppsCommand
import org.connectbot.util.HostConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TerminalBridgePortForwardTest {
    private val io = StandardTestDispatcher()
    private val main = StandardTestDispatcher()

    @Test
    fun cleanupBeforeCloseStartsReleasesListeningPort() {
        checkPortReleased { bridge, _ ->
            bridge.dispatchDisconnect(DisconnectReason.USER_REQUESTED)
        }
    }

    @Test
    fun cleanupWhileForwarderIsStoppingReleasesListeningPort() {
        checkPortReleased { bridge, forward ->
            bridge.dispatchDisconnect(DisconnectReason.USER_REQUESTED)
            io.scheduler.runCurrent()
            assertFalse(forward.isEnabled())
        }
    }

    @Test
    fun reconnectThenImmediateDisconnectReleasesPreviousListener() {
        checkPortReleased { bridge, _ ->
            val previous = bridge.transport
            bridge.startConnection()
            assertNotSame(previous, bridge.transport)
            // Cancel the queued connection before it opens a network connection.
            bridge.dispatchDisconnect(DisconnectReason.USER_REQUESTED)
        }
    }

    @Test
    fun disconnectBeforeTransportCreationStillNotifiesManager() {
        val bridge = createBridge()
        bridge.dispatchDisconnect(DisconnectReason.USER_REQUESTED)
        main.scheduler.runCurrent()
        io.scheduler.advanceUntilIdle()

        assertTrue(bridge.isDisconnected)
        verify(bridge.manager).onDisconnected(bridge)
    }

    @Test
    fun transportCancellationDoesNotStrandLaterWrites() {
        val bridge = createBridge()
        var writes = 0
        bridge.transport = object : SSH() {
            override suspend fun write(buffer: ByteArray) {
                writes++
                if (writes == 1) throw CancellationException("old writer cancelled")
            }
        }
        bridge.writeToTransport(1)
        io.scheduler.runCurrent()
        repeat(32) { bridge.writeToTransport(it) }
        io.scheduler.runCurrent()
        assertEquals(33, writes)
        bridge.cleanup()
    }

    @Test
    fun failedTransfersReportTheirCauseAndAllowTheNextWrite() = runTest(io) {
        val bridge = createBridge()
        val brokenPipe = IOException("broken pipe")
        val closedSession = IllegalStateException("session closed")
        var writes = 0
        bridge.transport = object : SSH() {
            override suspend fun write(buffer: ByteArray) {
                when (++writes) {
                    1 -> throw brokenPipe
                    2 -> throw closedSession
                }
            }
        }

        withTimeout(500) {
            for (failure in listOf(brokenPipe, closedSession)) {
                val reported = runCatching { bridge.writeTransfer(byteArrayOf(1)) }.exceptionOrNull()
                assertEquals(failure.javaClass, reported?.javaClass)
                assertEquals(failure.message, reported?.message)
            }
            bridge.writeTransfer(byteArrayOf(2))
        }
        bridge.cleanup()
        bridge.writeToTransport(3)
        io.scheduler.runCurrent()
        assertEquals(3, writes)
    }

    @Test
    fun transferAfterCleanupReturnsFailure() {
        val bridge = createBridge()
        bridge.cleanup()
        runTest(io) {
            val result = runCatching {
                withTimeout(500) { bridge.writeTransfer(byteArrayOf(1)) }
            }
            assertTrue("Unexpected result $result", result.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun cleanupFailsBothInFlightAndQueuedTransfers() = runTest(io) {
        val bridge = createBridge()
        var writes = 0
        bridge.transport = object : SSH() {
            override suspend fun write(buffer: ByteArray) {
                writes++
                awaitCancellation()
            }
        }
        val transfers = List(2) {
            async { runCatching { bridge.writeTransfer(byteArrayOf(1)) } }
        }
        io.scheduler.runCurrent()
        assertEquals(1, writes)

        bridge.cleanup()

        for (transfer in transfers) {
            val result = withTimeout(500) { transfer.await() }
            assertTrue("Unexpected result $result", result.exceptionOrNull() is IOException)
        }
        assertEquals(1, writes)
    }

    @Test
    fun customAppsAreAbsentOnNonSshTerminals() {
        for (transport in listOf(mock(Local::class.java), mock(Telnet::class.java))) {
            val bridge = createBridge()
            bridge.transport = transport
            `when`(transport.isSessionOpen()).thenReturn(true)
            bridge.onConnected()
            assertNull(bridge.customApps.value)
            bridge.cleanup()
        }
    }

    @Test
    fun appTunnelIsPrivateAndDisconnectReleasesTheBoundSocket() = runTest(io) {
        val bridge = createBridge()
        val client = mock(SshClient::class.java)
        val catalogue = mock(SshSession::class.java)
        val json = requireNotNull(javaClass.getResource("/sync/custom-0.162.0-9.json")).readText().replace("8080", "8123")
        // Discovery, an unavailable ownership probe, then both definition rechecks.
        `when`(client.openSession()).thenReturn(catalogue, null, catalogue, catalogue)
        `when`(catalogue.requestExec(customAppsCommand)).thenReturn(true)
        `when`(catalogue.stdout).thenAnswer {
            Channel<ByteArray>(1).apply {
                trySend(json.encodeToByteArray())
                close()
            }
        }
        `when`(catalogue.stderr).thenReturn(Channel<ByteArray>().apply { close() })
        `when`(catalogue.exitInfo).thenReturn(CompletableDeferred(SessionExit.Status(0)))
        val factory = mock(TransportFactory::class.java)
        val channel = mock(Transport::class.java)
        `when`(client.openDirectTcpipTransport("127.0.0.1", 8123)).thenReturn(factory)
        `when`(factory.create()).thenReturn(channel)
        attachSsh(bridge, client)
        val apps = requireNotNull(bridge.customApps.value)
        apps.open()
        io.scheduler.runCurrent()
        val app = (apps.result.value as CustomAppsResult.Visible).apps.single()
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, loopback).use { socket ->
            val port = socket.localPort
            `when`(client.localPortForward(InetSocketAddress(loopback, 0), "127.0.0.1", 8123)).thenReturn(StoppingForwarder(socket))
            val tunnels = requireNotNull((bridge.transport as SSH).customAppsSource()?.tunnels)
            apps.connect(app, confirmed = true, alternate = true) { assertEquals(CustomAppsSession.Outcome.READY, it) }
            io.scheduler.runCurrent()
            main.scheduler.runCurrent()
            io.scheduler.runCurrent()
            verify(catalogue, times(3)).requestExec(customAppsCommand)
            verify(channel).close()
            val tunnel = requireNotNull(apps.connections.value[app])
            assertEquals(port, tunnel.port)
            assertTrue(bridge.portForwards.isEmpty())
            bridge.dispatchDisconnect(DisconnectReason.IO_ERROR)
            io.scheduler.advanceUntilIdle()
            assertTrue(bridge.lostAppTunnels)
            assertFalse(tunnel.active())
            assertTrue(apps.connections.value.isEmpty())
            assertNull(bridge.customApps.value)
            assertNull(tunnels.bind(8123, true))
            ServerSocket(port, 1, loopback).use { assertTrue(it.isBound) }
        }
        bridge.cleanup()
    }

    @Test
    fun customAppsSessionExitRetainsUnreadOutputEvenIfTerminalReopensDuringDisconnect() {
        val bridge = createBridge()
        attachSsh(bridge, mock(SshClient::class.java))
        clearInvocations(bridge.manager)
        bridge.onOutputReceived()
        assertTrue(bridge.sessionAttention.snapshot().unreadOutput)
        doAnswer {
            // Dropping the apps session can display the terminal before disconnect finishes.
            assertNull(bridge.customApps.value)
            bridge.sessionAttention.onOpened()
        }.`when`(bridge.manager).onSessionEnded(bridge, DisconnectReason.SESSION_EXIT)

        bridge.dispatchDisconnect(DisconnectReason.SESSION_EXIT)

        assertFalse(bridge.isAwaitingClose())
        verify(bridge.manager).notifyBridgeStateChanged()
        bridge.cleanup()
    }

    @Test
    fun customAppsDisconnectCancelsRetry() = runTest(io) {
        checkCustomAppsCancellation { it.dispatchDisconnect(DisconnectReason.USER_REQUESTED) }
    }

    @Test
    fun customAppsTransportReplacementCancelsRetry() = runTest(io) {
        checkCustomAppsCancellation { it.transport = SSH() }
    }

    private suspend fun checkCustomAppsCancellation(endSession: (TerminalBridge) -> Unit) {
        val bridge = createBridge()
        val shell = mock(SshSession::class.java)
        val client = mock(SshClient::class.java)
        val extra = mock(SshSession::class.java)
        `when`(extra.stdout).thenReturn(Channel())
        `when`(extra.stderr).thenReturn(Channel())
        `when`(client.openSession()).thenReturn(null, extra)
        `when`(extra.requestExec(customAppsCommand)).thenReturn(true)
        attachSsh(bridge, client, shell)
        val apps = checkNotNull(bridge.customApps.value)
        assertEquals("prompted@destination", apps.destination)
        apps.open()
        io.scheduler.runCurrent()
        assertEquals(CustomAppsResult.Problem.REJECTED, apps.result.value)
        assertTrue(bridge.isSessionOpen)
        assertFalse(bridge.isDisconnected)
        apps.refresh()
        io.scheduler.runCurrent()
        verify(extra).requestExec(customAppsCommand)
        bridge.onConnected()
        assertEquals(apps, bridge.customApps.value)
        endSession(bridge)
        io.scheduler.runCurrent()
        verify(extra).close()
        assertNull(bridge.customApps.value)
        bridge.cleanup()
    }

    private fun attachSsh(bridge: TerminalBridge, client: SshClient, shell: SshSession = mock(SshSession::class.java)) {
        `when`(shell.stdout).thenReturn(Channel())
        `when`(shell.stderr).thenReturn(Channel())
        val ssh = SSH()
        ssh.host = bridge.host.copy(username = "prompted", hostname = "destination")
        ssh.setBridge(bridge)
        for ((name, value) in mapOf("client" to client, "session" to shell, "sessionOpen" to true, "authenticated" to true)) {
            SSH::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(ssh, value)
            }
        }
        bridge.transport = ssh
        `when`(bridge.manager.connectivityMonitor.getCurrentNetworkInfo()).thenReturn(null)
        bridge.onConnected()
    }

    private fun createBridge(): TerminalBridge {
        val manager = mock(TerminalManager::class.java, RETURNS_DEEP_STUBS)
        val profile = Profile(name = "test")
        `when`(manager.profileRepository.getByIdOrDefaultBlocking(null)).thenReturn(profile)
        `when`(manager.colorRepository.getColorsForSchemeBlocking(profile.colorSchemeId)).thenReturn(IntArray(256))
        `when`(manager.colorRepository.getDefaultColorsForSchemeBlocking(profile.colorSchemeId)).thenReturn(intArrayOf(7, 0))
        val host = Host(nickname = "test", isTemporary = true, profileId = null)
        // Avoid loading the native terminal renderer on the JVM.
        val bridge = mockConstruction(Class.forName("org.connectbot.terminal.TerminalEmulatorImpl")).use {
            TerminalBridge(manager, host, CoroutineDispatchers(io, io, main))
        }
        bridge.setOnDisconnectedListener(manager)
        return bridge
    }

    // Issue #2771. Keep connection work queued while the test controls shutdown order.
    private fun checkPortReleased(disconnect: (TerminalBridge, PortForward) -> Unit) {
        val bridge = createBridge()
        `when`(bridge.terminalEmulator.dimensions).thenReturn(TerminalDimensions(24, 80))
        bridge.startConnection()
        val ssh = bridge.transport as SSH

        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { listener ->
            val port = listener.localPort
            val forward = PortForward(
                hostId = bridge.host.id,
                nickname = "local",
                type = HostConstants.PORTFORWARD_LOCAL,
                sourcePort = port,
                destAddr = "localhost",
                destPort = 80,
            )
            forward.setIdentifier(StoppingForwarder(listener))
            forward.setEnabled(true)
            ssh.addPortForward(forward)

            disconnect(bridge, forward)
            assertFalse(listener.isClosed)
            main.scheduler.runCurrent()
            io.scheduler.advanceUntilIdle()

            ServerSocket(port, 1, loopback).use { assertTrue(it.isBound) }
        }
    }

    private class StoppingForwarder(private val listener: ServerSocket) : PortForwarder {
        override val boundHost = requireNotNull(listener.inetAddress.hostAddress)
        override val boundPort = listener.localPort
        override val isActive get() = !listener.isClosed

        override suspend fun stop() {
            // Model sshlib suspending to join the accept loop before closing its socket.
            delay(1)
            listener.close()
        }
    }
}
