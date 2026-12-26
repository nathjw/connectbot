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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.connectbot.data.entity.Host
import org.connectbot.di.CoroutineDispatchers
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
    ) = CustomAppsSession(context, CustomAppsSource(account, read), backgroundScope, CoroutineDispatchers(io, io, io))

    @Test
    fun optInIsQuietOncePerConnectionAndScopedToSavedDestination() = runTest(io) {
        val first = connect()
        testScheduler.runCurrent()
        assertEquals(false, first.loadOnConnect.value)
        assertEquals("dev@spark:2222", first.destination)
        first.setLoadOnConnect(true)
        first.close()
        listOf(
            host.copy(id = UUID.randomUUID()),
            host.copy(hostname = "elsewhere"),
            host.copy(username = "other"),
            host.copy(port = 22),
            host.copy(isTemporary = true),
        ).forEach { connect(it) }
        testScheduler.runCurrent()
        assertEquals(0, reads)
        val second = connect(host.copy(nickname = "renamed"))
        testScheduler.runCurrent()
        assertEquals(1, reads)
        assertEquals(true, second.loadOnConnect.value)
        second.open()
        second.open()
        second.setLoadOnConnect(false)
        second.close()
        val third = connect()
        testScheduler.runCurrent()
        assertNull(third.result.value)
        assertEquals(1, reads)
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
}
