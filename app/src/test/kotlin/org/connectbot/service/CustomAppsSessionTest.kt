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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.entity.Host
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.service.CustomAppsSession.Outcome
import org.connectbot.transport.AppTunnel
import org.connectbot.transport.AppTunnelSource
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CustomAppsSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = Host(username = "dev", hostname = "spark", port = 2222)
    private val io = StandardTestDispatcher()
    private var reads = 0

    private fun TestScope.connect(
        account: Host = host,
        read: suspend () -> CustomAppsResult = {
            reads++
            CustomAppsResult.Problem.EMPTY
        },
    ) = CustomAppsSession(context, CustomAppsSource(account, read = read), backgroundScope, CoroutineDispatchers(io, io, io))

    @Test
    fun discoveryIsOncePerVisitedConnectionWithOptOutScopedToSavedDestination() = runTest(io) {
        val first = connect()
        testScheduler.runCurrent()
        assertEquals(true, first.loadOnConnect.value)
        assertEquals("dev@spark:2222", first.destination)
        assertEquals(0, reads)
        repeat(2) { assertEquals(false, first.discover()) }
        assertEquals(1, reads)
        first.setLoadOnConnect(false)
        first.close()

        val optedOut = connect(host.copy(nickname = "renamed"))
        assertEquals(false, optedOut.discover())
        assertNull(optedOut.result.value)
        assertEquals(1, reads)
        optedOut.open()
        testScheduler.runCurrent()
        assertEquals(2, reads)

        listOf(
            host.copy(id = UUID.randomUUID()),
            host.copy(hostname = "elsewhere"),
            host.copy(username = "other"),
            host.copy(port = 22),
            host.copy(isTemporary = true),
        ).forEach { account ->
            val other = connect(account) { CustomAppsResult.Visible(listOf(web)) }
            assertEquals(true, other.discover())
            other.close()
        }
        optedOut.setLoadOnConnect(true)
        optedOut.close()
        val third = connect { CustomAppsResult.Visible(listOf(web)) }
        assertEquals(true, third.discover())
    }

    @Test
    fun allCatalogueProblemsFallBackToTheTerminal() = runTest(io) {
        CustomAppsResult.Problem.entries.forEach { problem ->
            val apps = connect { problem }
            assertEquals(false, apps.discover())
            assertEquals(problem, apps.result.value)
            apps.close()
        }
    }

    @Test
    fun twoHostsRefreshIndependentlyWithoutOverlappingReads() = runTest(io) {
        val pending = CompletableDeferred<CustomAppsResult>()
        val first = connect {
            reads++
            if (reads == 1) pending.await() else CustomAppsResult.Problem.EMPTY
        }
        val second = connect(host.copy(hostname = "other")) { CustomAppsResult.Problem.ABSENT }
        first.open()
        second.open()
        testScheduler.runCurrent()
        repeat(5) { first.refresh() }
        assertNull(first.result.value)
        assertEquals(CustomAppsResult.Problem.ABSENT, second.result.value)
        pending.complete(CustomAppsResult.Problem.DENIED)
        testScheduler.runCurrent()
        first.open()
        testScheduler.runCurrent()
        assertEquals(1, reads)
        assertEquals(CustomAppsResult.Problem.DENIED, first.result.value)
        first.refresh()
        testScheduler.runCurrent()
        assertEquals(CustomAppsResult.Problem.EMPTY, first.result.value)
        assertEquals(2, reads)
        assertEquals(CustomAppsResult.Problem.ABSENT, second.result.value)
    }

    @Test
    fun reconnectWithSameHostIdRejectsLateResponse() = runTest(io) {
        val pending = CompletableDeferred<CustomAppsResult>()
        val old = connect { withContext(NonCancellable) { pending.await() } }
        old.open()
        testScheduler.runCurrent()
        old.close()
        val replacement = connect()
        pending.complete(CustomAppsResult.Problem.DENIED)
        testScheduler.runCurrent()
        assertNull(old.result.value)
        assertNull(replacement.result.value)
    }

    private val web = SyncCustomApp("1", "Viewer", 8001, true, true, false, "/folder/a%20b")

    private fun TestScope.tunnelSession(tunnels: AppTunnelSource): CustomAppsSession {
        val source = CustomAppsSource(host, tunnels) { CustomAppsResult.Visible(listOf(web)) }
        return CustomAppsSession(context, source, backgroundScope, CoroutineDispatchers(io, io, io)).apply {
            open()
            testScheduler.runCurrent()
        }
    }

    @Test
    fun rechecksOwnershipAndNeverSilentlyChoosesAnAlternate() = runTest(io) {
        var managed = true
        val binds = mutableListOf<Boolean>()
        val outcomes = mutableListOf<Outcome>()
        val apps = tunnelSession(
            AppTunnelSource({ if (managed) it.toSet() else emptySet() }) { _, alternate ->
                binds.add(alternate)
                if (!alternate) null else AppTunnel(49321, { true }, { it == "http://127.0.0.1:49321/folder/a%20b" }) {}
            },
        )
        managed = false
        apps.connect(web, false, false) { outcomes.add(it) }
        testScheduler.runCurrent()
        assertEquals(listOf(Outcome.REVIEW), outcomes)
        assertEquals(emptyList<Boolean>(), binds)
        apps.connect(web, true, false) { outcomes.add(it) }
        testScheduler.runCurrent()
        assertEquals(Outcome.UNAVAILABLE, outcomes.last())
        assertEquals(listOf(false), binds)
        apps.connect(web, true, true) { outcomes.add(it) }
        testScheduler.runCurrent()
        assertEquals(Outcome.READY, outcomes.last())
        assertEquals(listOf(false, true), binds)
        apps.close()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun duplicateTapsCancelTimeoutAndRetryReleaseProvisionalHandles() = runTest(io) {
        var binds = 0
        var stops = 0
        val outcomes = mutableListOf<Outcome>()
        val apps = tunnelSession(
            AppTunnelSource({ it.toSet() }) { port, _ ->
                binds++
                AppTunnel(port, { true }, { if (binds < 3) awaitCancellation() else true }) { stops++ }
            },
        )
        fun tap() = apps.connect(web, false, false) { outcomes.add(it) }
        tap()
        apps.cancel()
        testScheduler.runCurrent()
        assertNull(apps.pending.value)
        assertEquals(0, binds)
        repeat(5) { tap() }
        testScheduler.runCurrent()
        assertEquals(1, binds)
        apps.cancel()
        testScheduler.runCurrent()
        assertEquals(1, stops)
        assertEquals(emptyList<Outcome>(), outcomes)
        tap()
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        assertEquals(2, stops)
        assertEquals(listOf(Outcome.FAILED), outcomes)
        tap()
        testScheduler.runCurrent()
        tap()
        testScheduler.runCurrent()
        assertEquals(3, binds)
        assertEquals(Outcome.READY, outcomes.last())
        apps.close()
        testScheduler.runCurrent()
        assertEquals(3, stops)
    }

    @Test
    fun completedActionReleasesSheetCallback() = runTest(io) {
        val apps = tunnelSession(AppTunnelSource({ it.toSet() }) { port, _ -> AppTunnel(port, { true }, { true }) {} })
        val action = CustomAppsSession::class.java.getDeclaredField("action").apply { isAccessible = true }
        apps.connect(web, false, false) { assertEquals(Outcome.READY, it) }
        testScheduler.runCurrent()
        assertNull(apps.pending.value)
        assertNull(action.get(apps))
        apps.connect(web, false, false) { error("Cancelled before launch") }
        apps.cancel()
        testScheduler.runCurrent()
        assertNull(action.get(apps))
        apps.close()
        testScheduler.runCurrent()
    }

    @Test
    fun detachAndSessionCloseQueueStopsOnIo() = runTest(io) {
        var stops = 0
        val apps = tunnelSession(
            AppTunnelSource({ it.toSet() }) { port, _ ->
                AppTunnel(port, { true }, { true }) { stops++ }
            },
        )
        fun attach() {
            apps.connect(web, false, false) { assertEquals(Outcome.READY, it) }
            testScheduler.runCurrent()
            assertEquals(1, apps.connections.value.size)
        }
        attach()
        apps.detach(web)
        val beforeDetachDrain = stops
        testScheduler.runCurrent()
        assertEquals(1, stops)
        attach()
        apps.close()
        val beforeCloseDrain = stops
        testScheduler.runCurrent()
        assertEquals(2, stops)
        assertEquals(listOf(0, 1), listOf(beforeDetachDrain, beforeCloseDrain))
    }

    @Test
    fun lateBindAfterDisconnectCannotReachTheReplacement() = runTest(io) {
        val release = CompletableDeferred<Unit>()
        var stops = 0
        val source = AppTunnelSource({ it.toSet() }) { port, _ ->
            withContext(NonCancellable) { release.await() }
            AppTunnel(port, { true }, { true }) { stops++ }
        }
        val old = tunnelSession(source)
        old.connect(web, false, false) { error("Late launch") }
        testScheduler.runCurrent()
        old.close()
        val replacement = tunnelSession(source)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, stops)
        assertNull(old.connections.value[web])
        assertNull(replacement.connections.value[web])
        replacement.close()
    }
}
