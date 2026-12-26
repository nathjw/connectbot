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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.entity.Host
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.service.CustomAppsSession.Outcome
import org.connectbot.service.CustomAppsSession.Request
import org.connectbot.transport.AppProcess
import org.connectbot.transport.AppTunnel
import org.connectbot.transport.AppTunnelSource
import org.connectbot.transport.Claim
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import org.connectbot.transport.ManagedApps
import org.connectbot.transport.StartResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ManagedAppsSessionTest {
    private val io = StandardTestDispatcher()
    private val viewer = SyncCustomApp("1", "Viewer", 8001, true, true, false, "/lab", "a".repeat(64))
    private var definition = viewer
    private val starts = mutableListOf<UUID>()
    private val outcomes = mutableListOf<Outcome>()
    private var stops = 0
    private var detached = 0
    private var binds = 0
    private var stopAccepted = true
    private var listener = true
    private var ownershipVerified = true
    private var ready = true
    private var group = 45
    private var exit: Int? = null
    private var occupied = false
    private var startResult = StartResult.SENT
    private var loseStopInspection = false
    private var slowFirst = false
    private var lost = false
    private var reply: CompletableDeferred<Unit>? = null
    private val host = Host(username = "dev", hostname = "spark", port = 2222)
    private val remote = object : ManagedApps {
        override suspend fun inspect(app: SyncCustomApp, launch: UUID?): AppProcess {
            if (app.id == "slow") awaitCancellation()
            if (lost) return AppProcess.Uncertain
            if (!occupied) return AppProcess.Stopped
            if (launch != null) {
                assertEquals(starts.last(), launch)
                exit?.let { return AppProcess.Exited(it) }
            }
            return AppProcess.Running(launch?.let { Claim(it, group, 123, 456) }, listener)
        }

        override suspend fun start(app: SyncCustomApp, revision: String, launch: UUID, previous: UUID?): StartResult {
            if (startResult == StartResult.REFUSED) return startResult
            starts.add(launch)
            occupied = startResult == StartResult.SENT
            reply?.await()
            return startResult
        }

        override suspend fun stop(app: SyncCustomApp, revision: String, claim: Claim): Boolean {
            stops++
            if (stopAccepted) occupied = false
            if (loseStopInspection) lost = true
            return stopAccepted
        }
    }

    private fun TestScope.session(): CustomAppsSession {
        val tunnels = AppTunnelSource({ if (listener && occupied && ownershipVerified) it.toSet() else emptySet() }) { port, _ ->
            binds++
            AppTunnel(port, { true }, { ready }) { detached++ }
        }
        val source = CustomAppsSource(host, tunnels, remote) {
            val apps = if (slowFirst) listOf(viewer.copy(id = "slow", port = 8000), definition) else listOf(definition)
            CustomAppsResult.Visible(apps, revision = "a".repeat(64))
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        return CustomAppsSession(context, source, backgroundScope, CoroutineDispatchers(io, io, io)).apply {
            open()
            testScheduler.runCurrent()
        }
    }

    private fun CustomAppsSession.tap(request: Request = Request.Start, current: () -> Boolean = { true }) {
        connect(definition, false, false, current, request) { outcomes.add(it) }
    }

    @Test
    fun listeningAppWithUnverifiedOwnershipRequiresReviewBeforeBinding() = runTest(io) {
        occupied = true
        val session = session()
        ownershipVerified = false
        session.tap(Request.Check)
        testScheduler.runCurrent()
        assertEquals(AppProcess.Running(null, true), session.processes.value[viewer])
        assertEquals(listOf(Outcome.REVIEW), outcomes)
        assertEquals(0, binds)
        assertTrue(session.connections.value.isEmpty())
        session.connect(viewer, confirmed = true, alternate = false) { outcomes.add(it) }
        testScheduler.runCurrent()
        assertEquals(listOf(Outcome.REVIEW, Outcome.READY), outcomes)
        assertTrue(starts.isEmpty())
    }

    @Test
    fun losingOwnershipDuringHttpStartupReleasesTunnelAndRequiresReview() = runTest(io) {
        ready = false
        val session = session()
        session.connect(viewer, confirmed = false, alternate = false, request = Request.Start) {
            assertEquals(1, detached)
            outcomes.add(it)
        }
        testScheduler.runCurrent()
        assertEquals(1, binds)
        assertTrue(outcomes.isEmpty())
        ownershipVerified = false
        testScheduler.advanceTimeBy(1001)
        assertEquals(listOf(Outcome.REVIEW), outcomes)
        assertEquals(1, detached)
        assertTrue(session.connections.value.isEmpty())
        assertEquals(1, starts.size)
        assertEquals(0, stops)
    }

    @Test
    fun refusedRerunPreservesSuccessfulExitButReportsThisAttemptSeparately() = runTest(io) {
        definition = viewer.copy(autoOpen = false)
        exit = 0
        val session = session()
        session.tap()
        testScheduler.runCurrent()
        startResult = StartResult.REFUSED
        session.tap()
        testScheduler.runCurrent()
        assertEquals(listOf(Outcome.UPDATED, Outcome.START_REFUSED), outcomes)
        assertEquals(AppProcess.Exited(0), session.processes.value[definition])
        assertEquals(1, starts.size)
        assertEquals(0, binds)
    }

    @Test
    fun refusedStartCanRecoverWithoutReconnecting() = runTest(io) {
        val session = session()
        startResult = StartResult.REFUSED
        session.tap()
        testScheduler.runCurrent()
        assertNull(session.pending.value)
        startResult = StartResult.SENT
        session.refresh()
        testScheduler.runCurrent()
        assertEquals(AppProcess.Stopped, session.processes.value[viewer])
        session.tap()
        testScheduler.runCurrent()
        assertEquals(1, starts.size)
        assertEquals(Outcome.READY, outcomes.last())
    }

    @Test
    fun refusalRestoresPreviousExitAndAmbiguousReplyBlocksRelaunch() = runTest(io) {
        val session = session()
        exit = 7
        session.tap()
        testScheduler.runCurrent()
        startResult = StartResult.REFUSED
        session.tap()
        testScheduler.runCurrent()
        assertEquals(AppProcess.Exited(7), session.processes.value[viewer])
        startResult = StartResult.UNKNOWN
        session.tap()
        testScheduler.advanceTimeBy(30_001)
        assertEquals(AppProcess.Uncertain, session.processes.value[viewer])
        session.tap()
        testScheduler.runCurrent()
        assertEquals(2, starts.size)
        occupied = true
        exit = null
        session.tap(Request.Check)
        testScheduler.runCurrent()
        val state = session.processes.value[viewer] as AppProcess.Running
        assertEquals(starts.last(), state.claim?.launch)
        assertEquals(Outcome.READY, outcomes.last())
    }

    @Test
    fun acknowledgedStopFinishesOnLaterCheckOrRefresh() = runTest(io) {
        for (refresh in listOf(false, true)) {
            val session = session()
            session.tap()
            testScheduler.runCurrent()
            val claim = requireNotNull((session.processes.value[viewer] as AppProcess.Running).claim)
            val before = stops
            loseStopInspection = true
            session.tap(Request.Stop(claim))
            testScheduler.runCurrent()
            assertEquals(AppProcess.Uncertain, session.processes.value[viewer])
            assertEquals(before, detached)
            lost = false
            if (refresh) session.refresh() else session.tap(Request.Check)
            testScheduler.runCurrent()
            assertEquals(AppProcess.Stopped, session.processes.value[viewer])
            assertEquals(before + 1, stops)
            assertEquals(before + 1, detached)
            assertTrue(session.connections.value.isEmpty())
            session.close()
        }
    }

    @Test
    fun readinessTimeoutRetainsRunningClaimForStop() = runTest(io) {
        listener = false
        val session = session()
        session.tap()
        testScheduler.advanceTimeBy(30_001)
        assertEquals(Outcome.FAILED, outcomes.last())
        val expected = Claim(starts.single(), group, 123, 456)
        assertEquals(AppProcess.Running(expected, false), session.processes.value[viewer])
        session.tap(Request.Stop(expected))
        testScheduler.runCurrent()
        assertEquals(1, stops)
        assertEquals(AppProcess.Stopped, session.processes.value[viewer])
    }

    @Test
    fun discoveryTimeoutStillOffersCheckForSecondApp() = runTest(io) {
        slowFirst = true
        val session = session()
        testScheduler.advanceTimeBy(5001)
        assertEquals(AppProcess.Uncertain, session.processes.value[viewer])
        session.tap(Request.Check)
        testScheduler.runCurrent()
        assertEquals(AppProcess.Stopped, session.processes.value[viewer])
        assertTrue(starts.isEmpty())
        session.tap()
        testScheduler.runCurrent()
        assertEquals(Outcome.READY, outcomes.last())
    }

    @Test
    fun simultaneousTapsWaitForHttpAndOpenOnce() = runTest(io) {
        ready = false
        val session = session()
        repeat(4) { session.tap() }
        assertEquals(Request.Start, session.request.value)
        testScheduler.runCurrent()
        assertEquals(1, starts.size)
        assertEquals(1, binds)
        assertTrue(outcomes.isEmpty())
        ready = true
        testScheduler.advanceTimeBy(1100)
        assertEquals(listOf(Outcome.READY), outcomes)
        assertEquals(1, session.connections.value.size)
        session.detach(viewer)
        testScheduler.runCurrent()
        assertEquals(0, stops)
        session.tap(Request.Check)
        testScheduler.runCurrent()
        assertEquals(2, binds)
        assertEquals(1, starts.size)
    }

    @Test
    fun desktopStartsFirstOrChangesDefinition() = runTest(io) {
        val session = session()
        definition = viewer.copy(port = 8081)
        session.connect(viewer, false, false, request = Request.Start) {}
        testScheduler.runCurrent()
        assertEquals(CustomAppsSession.Change(viewer, definition), session.change.value)
        session.tap()
        testScheduler.runCurrent()
        assertTrue(starts.isEmpty())
        session.acknowledgeChange()
        occupied = true
        session.tap()
        testScheduler.runCurrent()
        assertEquals(listOf(Outcome.READY), outcomes)
        assertTrue(starts.isEmpty())
        assertNull((session.processes.value[definition] as AppProcess.Running).claim)
    }

    @Test
    fun slowStartupAndLostAckReconcileWithoutRestart() = runTest(io) {
        val session = session()
        listener = false
        session.tap()
        testScheduler.runCurrent()
        lost = true
        testScheduler.advanceTimeBy(30_001)
        assertEquals(AppProcess.Uncertain, session.processes.value[viewer])
        assertEquals(listOf(Outcome.FAILED), outcomes)
        session.tap()
        session.tap(Request.Check)
        testScheduler.runCurrent()
        assertEquals(0, binds)
        listener = true
        lost = false
        session.tap(Request.Check)
        testScheduler.runCurrent()
        assertEquals(Outcome.READY, outcomes.last())
        assertEquals(1, starts.size)
    }

    @Test
    fun jobsCompleteWithoutListeningAndGetDistinctIds() = runTest(io) {
        definition = viewer.copy(autoOpen = false)
        listener = false
        val session = session()
        for (code in listOf(0, 7)) {
            exit = code
            session.tap()
            testScheduler.runCurrent()
            assertEquals(AppProcess.Exited(code), session.processes.value[definition])
        }
        assertEquals(2, starts.distinct().size)
        assertEquals(0, binds)
        assertEquals(listOf(Outcome.UPDATED, Outcome.UPDATED), outcomes)
    }

    @Test
    fun failedStopKeepsTunnelAndStaleConfirmationCannotStopReplacement() = runTest(io) {
        val session = session()
        session.tap()
        testScheduler.runCurrent()
        val stop = Request.Stop(requireNotNull((session.processes.value[viewer] as AppProcess.Running).claim))
        stopAccepted = false
        session.tap(stop)
        testScheduler.runCurrent()
        assertEquals(Outcome.STOP_FAILED, outcomes.last())
        assertEquals(0, detached)
        assertEquals(1, stops)
        session.tap(Request.Check)
        testScheduler.runCurrent()
        group++
        stopAccepted = true
        session.tap(stop)
        testScheduler.runCurrent()
        assertEquals(1, stops)
        assertEquals(0, detached)
    }

    @Test
    fun successfulStopChecksStateAndDetaches() = runTest(io) {
        val session = session()
        session.tap()
        testScheduler.runCurrent()
        val stop = Request.Stop(requireNotNull((session.processes.value[viewer] as AppProcess.Running).claim))
        repeat(2) { session.tap(stop) }
        testScheduler.runCurrent()
        assertEquals(1, stops)
        assertEquals(1, detached)
        assertEquals(AppProcess.Stopped, session.processes.value[viewer])
    }

    @Test
    fun reconnectMidLaunchNeitherOpensNorStopsAndLosesStopAuthority() = runTest(io) {
        reply = CompletableDeferred()
        val session = session()
        session.tap()
        testScheduler.runCurrent()
        session.close()
        val next = session()
        reply?.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, starts.size)
        assertTrue(outcomes.isEmpty())
        assertEquals(0, stops)
        assertNull((next.processes.value[viewer] as AppProcess.Running).claim)
        next.tap(Request.Check) { false }
        testScheduler.runCurrent()
        assertTrue(outcomes.isEmpty())
        assertTrue(next.connections.value.isEmpty())
        assertEquals(1, detached)
    }
}
