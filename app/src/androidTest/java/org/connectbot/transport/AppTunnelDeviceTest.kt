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

import android.content.pm.ActivityInfo
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.HiltComponentActivity
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.entity.Host
import org.connectbot.data.entity.PortForward
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.service.CustomAppsSession
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig
import org.connectbot.ui.screens.console.CustomAppsScreen
import org.connectbot.ui.theme.ConnectBotTheme
import org.connectbot.util.HostConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** Opt-in emulator test against three host-key-pinned SSH endpoints. See docs/nvidia-sync.md. */
@HiltAndroidTest
class AppTunnelDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test
    fun browserHandoff() {
        val args = InstrumentationRegistry.getArguments()
        val key = args.getString("fixtureHostKey")
        assumeNotNull(key)
        hiltRule.inject()
        val ssh = runBlocking { connect(39111, requireNotNull(key)) }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val real = requireNotNull(ssh.customAppsSource())
            val source = CustomAppsSource(real.host, real.tunnels) { CustomAppsResult.Visible(listOf(web)) }
            ActivityScenario.launch(HiltComponentActivity::class.java).use { scenario ->
                lateinit var session: CustomAppsSession
                scenario.onActivity { activity ->
                    session = CustomAppsSession(activity, source, owner, CoroutineDispatchers(Dispatchers.Default, Dispatchers.IO, Dispatchers.Main))
                    session.open()
                    activity.setContent { ConnectBotTheme { CustomAppsScreen(session) {} } }
                }
                compose.waitUntil(10_000) { session.result.value != null }
                compose.onNodeWithText("Review").performClick()
                compose.onNodeWithText("Open").performClick()
                if (args.getString("noBrowser") == "true") {
                    compose.waitUntil(10_000) { session.pending.value == null }
                    compose.onNodeWithText("Couldn’t open a browser.", substring = true).assertIsDisplayed()
                } else {
                    compose.waitUntil(10_000) { scenario.state == Lifecycle.State.CREATED }
                    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                    automation.executeShellCommand("input keyevent KEYCODE_BACK").use { }
                    compose.waitUntil(10_000) { scenario.state == Lifecycle.State.RESUMED }
                    compose.onNodeWithText("Connected").assertIsDisplayed()
                    compose.onNodeWithText(web.name).performClick()
                }
                val address = requireNotNull(web.phoneAddress(web.port))
                compose.onNodeWithText(address).performScrollTo().assertIsDisplayed()
                val tunnel = requireNotNull(session.connections.value[web])
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                compose.waitUntil(10_000) {
                    InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.orientation ==
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                }
                scenario.onActivity { activity ->
                    activity.setContent { ConnectBotTheme { CustomAppsScreen(session) {} } }
                }
                assertTrue(tunnel.active())
                assertTrue(runBlocking { tunnel.ready(address) })
                session.close()
            }
        } finally {
            owner.cancel()
            runBlocking { ssh.close() }
        }
    }

    private val web = SyncCustomApp("1", "Fixture", 39101, true, true, false, "/nested/a%20b/")
    private val loopback = InetAddress.getByName(APP_LOOPBACK)

    @Test
    fun liveForwarding() {
        val key = InstrumentationRegistry.getArguments().getString("fixtureHostKey")
        assumeNotNull(key)
        runBlocking {
            withTimeout(60_000) {
                val first = connect(39111, requireNotNull(key))
                val second = connect(39112, key, APP_LOOPBACK)
                val denied = connect(39113, key)
                try {
                    val saved = PortForward(
                        hostId = requireNotNull(first.host).id,
                        nickname = "saved",
                        type = HostConstants.PORTFORWARD_LOCAL,
                        sourcePort = web.port,
                        destAddr = APP_LOOPBACK,
                        destPort = web.port,
                        startEnabled = false,
                    )
                    first.addPortForward(saved)
                    val a = requireNotNull(first.customAppsSource()?.tunnels)
                    val b = requireNotNull(second.customAppsSource()?.tunnels)
                    val c = requireNotNull(denied.customAppsSource()?.tunnels)
                    ServerSocket(web.port, 1, loopback).use {
                        assertNull(a.bind(web.port, false))
                        assertTrue(it.isBound)
                    }
                    val one = requireNotNull(a.bind(web.port, false))
                    assertEquals(web.port, one.port)
                    assertTrue(one.ready(web.phoneAddress(one.port)))
                    assertTrue(one.ready(null))
                    assertNull(b.bind(web.port, false))
                    val two = requireNotNull(b.bind(web.port, true))
                    assertTrue(two.port != one.port)
                    assertTrue(two.ready(web.phoneAddress(two.port)))
                    assertEquals(listOf(saved), first.getPortForwards())
                    assertFalse(saved.isEnabled())
                    assertNull(saved.getIdentifier())
                    val unreachable = requireNotNull(a.bind(39102, false))
                    val refused = requireNotNull(c.bind(web.port, true))
                    for (tunnel in listOf(unreachable, refused)) {
                        assertFalse(tunnel.ready(web.phoneAddress(tunnel.port)))
                        assertFalse(runCatching { tunnel.ready(null) }.getOrDefault(false))
                        tunnel.stop()
                    }
                    one.stop()
                    assertFalse(one.active())
                    val again = requireNotNull(a.bind(web.port, false))
                    first.close()
                    assertFalse(again.active())
                    assertTrue(two.ready(web.phoneAddress(two.port)))
                    second.close()
                    for (port in listOf(web.port, two.port, refused.port, unreachable.port)) {
                        ServerSocket(port, 1, loopback).use { assertTrue(it.isBound) }
                    }
                } finally {
                    first.close()
                    second.close()
                    denied.close()
                }
            }
        }
    }

    private suspend fun connect(sshPort: Int, pinned: String, address: String = "10.0.2.2"): SSH {
        val connection = SshClient(
            SshClientConfig {
                host = address
                port = sshPort
                hostKeyVerifier = object : HostKeyVerifier {
                    override suspend fun verify(key: org.connectbot.sshlib.PublicKey) = Base64.encodeToString(key.encoded, Base64.NO_WRAP) == pinned
                }
            },
        )
        check(connection.connect() is ConnectResult.Success)
        check(connection.authenticatePassword("tester", "fixture") is AuthResult.Success)
        return SSH().apply {
            host = Host(username = "tester", hostname = address, port = sshPort)
            for ((field, value) in mapOf("client" to connection, "authenticated" to true, "sessionOpen" to true)) {
                SSH::class.java.getDeclaredField(field).apply { isAccessible = true }.set(this, value)
            }
        }
    }
}
