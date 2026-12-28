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

package org.connectbot

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_BEHIND
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import androidx.navigation.testing.TestNavHostController
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.connectbot.data.EntityIds
import org.connectbot.data.HostRepository
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.SyncCustomApps
import org.connectbot.data.SyncCustomAppsReader
import org.connectbot.data.entity.Fido2Transport
import org.connectbot.data.entity.Host
import org.connectbot.data.entity.KnownHost
import org.connectbot.data.keyboard.KeyboardItem
import org.connectbot.data.keyboard.KeyboardLayout
import org.connectbot.data.keyboard.KeyboardRepository
import org.connectbot.data.keyboard.VolumeButton
import org.connectbot.data.keyboard.VolumeKeyAction
import org.connectbot.data.migration.migrateVolumeKeys
import org.connectbot.di.CoroutineDispatchers
import org.connectbot.fido2.Fido2Manager
import org.connectbot.service.AuthBannerQueue
import org.connectbot.service.CustomAppsSession
import org.connectbot.service.DisconnectAction
import org.connectbot.service.DisconnectPolicy
import org.connectbot.service.DisconnectReason
import org.connectbot.service.ModifierLevel
import org.connectbot.service.ModifierState
import org.connectbot.service.PromptManager
import org.connectbot.service.PromptRequest
import org.connectbot.service.SessionAttention
import org.connectbot.service.TerminalBridge
import org.connectbot.service.TerminalEmulatorKeyDispatcher
import org.connectbot.service.TerminalKeyListener
import org.connectbot.service.TerminalManager
import org.connectbot.sshlib.KeyFingerprint
import org.connectbot.sshlib.PublicKey
import org.connectbot.sshlib.SshClient
import org.connectbot.terminal.DelKeyMode
import org.connectbot.terminal.ProgressState
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.transport.AppProcess
import org.connectbot.transport.AppTunnel
import org.connectbot.transport.AppTunnelSource
import org.connectbot.transport.Claim
import org.connectbot.transport.CustomAppsResult
import org.connectbot.transport.CustomAppsSource
import org.connectbot.transport.ManagedApps
import org.connectbot.transport.SSH
import org.connectbot.transport.StartResult
import org.connectbot.ui.LocalTerminalManager
import org.connectbot.ui.navigation.navigateToConsole
import org.connectbot.ui.navigation.safePopBackStack
import org.connectbot.ui.screens.console.ConsoleScreen
import org.connectbot.ui.screens.console.ConsoleUiState
import org.connectbot.ui.screens.console.ConsoleViewModel
import org.connectbot.ui.screens.console.CustomAppsScreen
import org.connectbot.ui.screens.console.FontSizeNotice
import org.connectbot.ui.screens.console.SessionPickerDialog
import org.connectbot.ui.theme.ConnectBotTheme
import org.connectbot.util.HostConstants
import org.connectbot.util.PreferenceConstants
import org.connectbot.util.TerminalFontWeight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.UUID
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ConsoleScreenTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @Inject lateinit var keyboardRepository: KeyboardRepository

    private lateinit var navController: TestNavHostController

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    private fun mockTerminalBridge(): TerminalBridge {
        val bridge = mock(TerminalBridge::class.java)
        val fido2Manager = mock(Fido2Manager::class.java)
        `when`(fido2Manager.waitingForNfcSigning).thenReturn(MutableStateFlow(false))
        `when`(fido2Manager.signingRequest).thenReturn(MutableStateFlow(null))
        `when`(fido2Manager.nfcSigningTagLost).thenReturn(MutableStateFlow(false))
        `when`(bridge.fido2Manager).thenReturn(fido2Manager)
        return bridge
    }

    private fun setContent(
        mockTerminalManager: TerminalManager? = null,
        mockConsoleViewModel: ConsoleViewModel? = null,
        lifecycleOwner: LifecycleOwner = composeTestRule.activity,
        onAutomaticBack: () -> Unit = {},
        keyboardController: SoftwareKeyboardController? = null,
    ) {
        composeTestRule.setContent {
            val context = LocalContext.current
            navController = remember {
                TestNavHostController(context).apply {
                    navigatorProvider.addNavigator(ComposeNavigator())
                }
            }
            ConnectBotTheme {
                CompositionLocalProvider(
                    LocalTerminalManager provides mockTerminalManager,
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalSoftwareKeyboardController provides (keyboardController ?: LocalSoftwareKeyboardController.current),
                ) {
                    NavHost(navController = navController, startDestination = "start") {
                        composable("start") { Text("Host list") }
                        composable(
                            route = "console/{hostId}",
                            arguments = listOf(navArgument("hostId") { type = NavType.StringType }),
                        ) {
                            if (mockConsoleViewModel != null) {
                                ConsoleScreen(
                                    onNavigateBack = {
                                        onAutomaticBack()
                                        navController.safePopBackStack()
                                    },
                                    onNavigateToPortForwards = {},
                                    viewModel = mockConsoleViewModel,
                                )
                            } else {
                                ConsoleScreen(
                                    onNavigateBack = {
                                        onAutomaticBack()
                                        navController.safePopBackStack()
                                    },
                                    onNavigateToPortForwards = {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun navigateToConsoleScreen(hostId: UUID = EntityIds.NONE) {
        composeTestRule.runOnUiThread {
            navController.navigate("console/$hostId")
        }
    }

    private fun consoleBridge(host: Host, prompts: PromptManager = PromptManager(), connecting: Boolean = false): TerminalBridge {
        val emulator = TerminalEmulatorFactory.create()
        val keyHandler = TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator))
        val bridge = mockTerminalBridge()
        `when`(bridge.host).thenReturn(host)
        `when`(bridge.isSessionOpen).thenReturn(!connecting)
        `when`(bridge.isConnecting).thenReturn(connecting)
        `when`(bridge.sessionAttention).thenReturn(SessionAttention())
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.activeProfile).thenReturn(MutableStateFlow(host.profileId?.let { TerminalBridge.ActiveProfile(it, it) }))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Delete))
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        `when`(bridge.promptManager).thenReturn(prompts)
        `when`(bridge.keyHandler).thenReturn(keyHandler)
        return bridge
    }

    private fun showBridges(
        vararg bridges: TerminalBridge,
        manager: TerminalManager? = null,
        configure: (ConsoleViewModel) -> Unit = {},
    ) {
        val state = MutableStateFlow(ConsoleUiState(bridges = bridges.toList(), isLoading = false))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(state)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        for (index in bridges.indices) {
            doAnswer { state.value = state.value.copy(currentBridgeIndex = index) }.`when`(viewModel).selectBridge(index)
        }
        configure(viewModel)
        setContent(mockTerminalManager = manager, mockConsoleViewModel = viewModel)
        navigateToConsoleScreen(bridges.first().host.id)
        composeTestRule.waitForIdle()
    }

    private fun openShortcutConsole(
        profileId: UUID? = null,
        prompts: PromptManager = PromptManager(),
        apps: CustomAppsSession? = null,
        sessions: MutableStateFlow<CustomAppsSession?> = MutableStateFlow(apps),
    ): TerminalBridge {
        val host = Host(id = UUID(0, 1), nickname = if (apps == null) "Volume bindings" else "spark-01", profileId = profileId)
        val bridge = consoleBridge(host, prompts)
        showBridges(bridge) { viewModel ->
            if (sessions.value != null) {
                `when`(viewModel.customApps(bridge)).thenReturn(sessions)
                `when`(bridge.canFowardPorts()).thenReturn(true)
            }
        }
        if (sessions.value == null) composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        return bridge
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun loginShowsChangedKeyWarningAndActualHostBeforeApproval() = runBlocking {
        val host = Host(nickname = "Work", hostname = "spark.example.org")
        val prompts = PromptManager()
        val bridge = consoleBridge(host, prompts, connecting = true)
        val manager = mock(TerminalManager::class.java)
        val repository = mock(HostRepository::class.java)
        val key = PublicKey("ssh-ed25519", byteArrayOf(1, 2, 3, 4))
        val known = KnownHost(hostId = host.id, hostname = host.hostname, port = host.port, hostKeyAlgo = key.type, hostKey = byteArrayOf(9))
        `when`(manager.res).thenReturn(composeTestRule.activity.resources)
        `when`(manager.hostRepository).thenReturn(repository)
        `when`(repository.getKnownHostsForHostBlocking(host.id)).thenReturn(listOf(known))
        showBridges(bridge)
        val verifier = SSH(host, bridge, manager).ConnectBotHostKeyVerifier()
        val verification = async(Dispatchers.IO) { verifier.verify(key) }
        try {
            composeTestRule.waitUntil(5000) { prompts.promptState.value != null }
            composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
            composeTestRule.onNodeWithText("IDENTIFICATION HAS CHANGED", substring = true).assertIsDisplayed()
            composeTestRule.onNodeWithText(host.hostname, substring = true).assertIsDisplayed()
            composeTestRule.onNodeWithText(KeyFingerprint.sha256(key.encoded), substring = true).assertIsDisplayed()
            verify(repository, never()).saveKnownHostBlocking(host, host.hostname, host.port, key.type, key.encoded)
            composeTestRule.onNodeWithText("Yes").performClick()
            assertTrue(verification.await())
        } finally {
            prompts.cancelPrompt()
        }
        verify(repository).saveKnownHostBlocking(host, host.hostname, host.port, key.type, key.encoded)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun loginIdentifiesEachHopEvenWithTheSameNickname() = runBlocking {
        val jump = Host(nickname = "Work", hostname = "gateway.example", port = 2222)
        val destination = Host(nickname = "Work", hostname = "spark.example", jumpHostId = jump.id)
        val prompts = PromptManager()
        val bridge = consoleBridge(destination, prompts, connecting = true)
        val manager = mock(TerminalManager::class.java)
        `when`(manager.res).thenReturn(composeTestRule.activity.resources)
        val ssh = SSH(destination, bridge, manager)
        showBridges(bridge)

        suspend fun checkPrompt(label: String, capture: String, login: suspend () -> Unit) {
            val pending = async(start = CoroutineStart.UNDISPATCHED) { login() }
            try {
                composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
                composeTestRule.onNodeWithText(label).assertIsDisplayed()
                composeTestRule.onNodeWithText("Username:").assertIsDisplayed()
                captureApps(capture)
            } finally {
                pending.cancelAndJoin()
                prompts.cancelPrompt()
            }
        }

        checkPrompt("Jump host · gateway.example:2222", "jump-username") { ssh.authenticateJumpHost(mock(SshClient::class.java), jump) }
        checkPrompt("Destination · spark.example", "target-username") { ssh.authenticate() }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun loginShowsTheFido2PeerThroughPinUsbTouchAndNfcTap() = runBlocking<Unit> {
        val prompts = mock(PromptManager::class.java)
        val prompt = MutableStateFlow<PromptRequest?>(null)
        `when`(prompts.promptState).thenReturn(prompt)
        val bridge = consoleBridge(Host(nickname = "Work", hostname = "spark.example"), prompts, connecting = true)
        val ssh = mock(SSH::class.java)
        val peer = MutableStateFlow<String?>(null)
        `when`(ssh.fido2Peer).thenReturn(peer)
        `when`(bridge.transport).thenReturn(ssh)
        val nfc = MutableStateFlow(false)
        val signing = MutableStateFlow<Fido2Manager.SigningRequest?>(null)
        `when`(bridge.fido2Manager.awaitFreshUsbConnection()).thenReturn(true)
        `when`(bridge.fido2Manager.waitingForNfcSigning).thenReturn(nfc)
        `when`(bridge.fido2Manager.signingRequest).thenReturn(signing)
        showBridges(bridge)

        val gateway = "Jump host · operator@gateway.example:2222"
        val target = "Destination · user@spark.example"
        fun checkPin(label: String) {
            composeTestRule.runOnIdle {
                signing.value = null
                peer.value = label
                prompt.value = PromptRequest.Fido2PinPrompt("Work key", null)
            }
            composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.fido2_pin_title)).assertIsDisplayed()
            composeTestRule.onNodeWithText(label).assertIsDisplayed()
            composeTestRule.onNodeWithText("Work").assertDoesNotExist()
        }

        checkPin(gateway)
        captureApps("jump-fido2-pin")
        composeTestRule.runOnIdle { prompt.value = PromptRequest.Fido2ConnectPrompt("Work key", byteArrayOf(1), Fido2Transport.USB) }
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.fido2_connect_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(gateway).assertIsDisplayed()
        composeTestRule.runOnIdle {
            prompt.value = null
            signing.value = Fido2Manager.SigningRequest(bridge)
        }
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.fido2_usb_touch)).assertIsDisplayed()
        composeTestRule.onNodeWithText(gateway).assertIsDisplayed()
        captureApps("jump-fido2-usb")

        checkPin(target)
        composeTestRule.onNodeWithText(gateway).assertDoesNotExist()
        composeTestRule.runOnIdle {
            prompt.value = null
            signing.value = Fido2Manager.SigningRequest(bridge)
            nfc.value = true
        }
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.fido2_nfc_tap_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(target).assertIsDisplayed()
        captureApps("target-fido2-nfc")
        composeTestRule.runOnIdle {
            nfc.value = false
            signing.value = null
            peer.value = null
        }
        composeTestRule.onNodeWithText(target).assertDoesNotExist()
        composeTestRule.onNodeWithText("Work").assertIsDisplayed()
        verify(bridge.fido2Manager).awaitFreshUsbConnection()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h240dp-xhdpi")
    fun loginKeepsFido2PeerVisibleWhileScrollingThePinPromptWithoutAShell() = runBlocking {
        val prompts = PromptManager()
        val bridge = consoleBridge(Host(nickname = "Work", wantSession = false), prompts, connecting = true)
        val ssh = mock(SSH::class.java)
        val peer = "Jump host · operator@gateway.example:2222"
        `when`(ssh.fido2Peer).thenReturn(MutableStateFlow(peer))
        `when`(bridge.transport).thenReturn(ssh)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { prompts.requestFido2Pin("Work key") }
        try {
            showBridges(bridge)
            composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.fido2_cancel)).performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithText(peer).assertIsDisplayed()
            captureApps("jump-fido2-compact")
        } finally {
            prompts.cancelPrompt()
            pending.cancelAndJoin()
        }
    }

    @Test
    fun loginShowsPlainBannerWithSourceWhileWaitingForAuthentication() {
        val bridge = consoleBridge(Host(nickname = "Destination"), connecting = true)
        val queue = AuthBannerQueue()
        `when`(bridge.authBanners).thenReturn(queue.authBanners)
        showBridges(bridge)
        val message = "Approve sign-in on your other device."
        queue.enqueue("Jump host", message, emptyList(), "en")
        composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
        composeTestRule.onNodeWithText("Authentication message from Jump host").assertIsDisplayed()
        composeTestRule.onNodeWithText(message).assertIsDisplayed()
        queue.dismissFrom("Jump host")
        composeTestRule.onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun customAppsOutputDuringDiscoverySurvivesSessionExit() {
        val io = StandardTestDispatcher()
        val host = Host(hostname = "spark")
        val bridge = consoleBridge(host)
        val pending = CompletableDeferred<CustomAppsResult>()
        val apps = CustomAppsSession(composeTestRule.activity, CustomAppsSource(host) { pending.await() }, TestScope(io), CoroutineDispatchers(io, io, io))
        val sessions = MutableStateFlow<CustomAppsSession?>(apps)
        showBridges(bridge, manager = TerminalManager()) { viewModel ->
            `when`(viewModel.customApps(bridge)).thenReturn(sessions)
        }
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Looking for apps…").assertIsDisplayed()
        io.scheduler.runCurrent()
        val attention = bridge.sessionAttention
        attention.onOutput()
        attention.onEnded(DisconnectReason.SESSION_EXIT)
        assertEquals(
            DisconnectAction.ShowReconnectOverlay,
            DisconnectPolicy.decide(DisconnectReason.SESSION_EXIT, host.quickDisconnect, host.stayConnected, attention.snapshot().unreadOutput),
        )
        `when`(bridge.isDisconnected).thenReturn(true)
        `when`(bridge.disconnectReason).thenReturn(DisconnectReason.SESSION_EXIT)
        apps.close()
        sessions.value = null
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reconnect").assertIsDisplayed()
        assertFalse(attention.snapshot().unreadOutput)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi-qwerty")
    fun customAppsRememberTerminalAndScrollAcrossSessionPickerSwitches() {
        val io = StandardTestDispatcher()
        val first = consoleBridge(Host(nickname = "A", hostname = "spark"))
        val second = consoleBridge(Host(nickname = "B", hostname = "other"))
        val entries = List(30) { SyncCustomApp("$it", "App $it", 8000 + it, true, true, false, "/") }
        val source = CustomAppsSource(first.host) { CustomAppsResult.Visible(entries) }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        io.scheduler.runCurrent()
        val sessions = MutableStateFlow<CustomAppsSession?>(apps)
        `when`(first.customApps).thenReturn(sessions)
        `when`(second.customApps).thenReturn(MutableStateFlow(null))
        showBridges(first, second, manager = TerminalManager()) { viewModel ->
            `when`(viewModel.customApps(first)).thenReturn(sessions)
        }
        io.scheduler.runCurrent()
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("App 25"))
        composeTestRule.onNodeWithText("Terminal").performClick()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        first.sessionAttention.onOutput()
        assertFalse(first.sessionAttention.snapshot().unreadOutput)
        for (nickname in listOf("B", "A")) {
            composeTestRule.onNodeWithContentDescription("Switch session").performClick()
            composeTestRule.onNodeWithText(nickname).performClick()
            composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        }
        composeTestRule.onNodeWithContentDescription("Custom Apps").performClick()
        composeTestRule.onNodeWithText("App 25").assertIsDisplayed()
        first.sessionAttention.onOutput()
        assertTrue(first.sessionAttention.snapshot().unreadOutput)
        apps.close()
    }

    private fun captureApps(name: String) {
        val directory = System.getenv("CONNECTBOT_SCREENSHOT_DIR") ?: return
        val image = composeTestRule.runOnIdle {
            val console = composeTestRule.activity.window.decorView
            Bitmap.createBitmap(console.width, console.height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                console.draw(canvas)
                ShadowDialog.getShownDialogs().lastOrNull { dialog -> dialog.isShowing }?.window?.decorView?.let { dialog ->
                    canvas.drawColor(0x66000000)
                    canvas.translate((console.width - dialog.width) / 2f, (console.height - dialog.height) / 2f)
                    dialog.draw(canvas)
                }
            }
        }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-night-xhdpi-qwerty")
    fun customAppsLandFirstAndTerminalRoundTripReusesTheSession() {
        val io = StandardTestDispatcher()
        val entries = listOf(
            SyncCustomApp("2", "JupyterLab", 8888, true, true, false, "/lab"),
            SyncCustomApp("1", "Open WebUI", 8080, true, true, false, "/"),
            SyncCustomApp("3", "Model API", 8000, true, false, false, "/"),
            SyncCustomApp("4", "Metrics", 9090, true, false, false, "/"),
            SyncCustomApp("5", "Training shell", 2222, true, false, true, "/"),
        )
        var reads = 0
        val tunnels = AppTunnelSource({ setOf(8888, 8000) }) { _, _ -> error("Unexpected automatic connection") }
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark-01"), tunnels) {
            reads++
            CustomAppsResult.Visible(entries)
        }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        openShortcutConsole(apps = apps)
        composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
        io.scheduler.runCurrent()
        composeTestRule.waitForIdle()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("JupyterLab").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open apps first on this host").assertIsOn()
        composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
        composeTestRule.onNodeWithTag("terminal_keyboard").assertDoesNotExist()
        captureApps("apps-first")
        composeTestRule.onNodeWithText("Terminal").assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Custom Apps").performClick()
        composeTestRule.onNodeWithText("JupyterLab").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        assertEquals(1, reads)
        apps.close()
    }

    @Test
    fun customAppsRecheckTheSameHostAfterReconnectAndHonourItsPreference() {
        val io = StandardTestDispatcher()
        val host = Host(username = "dev", hostname = "spark")
        var reads = 0
        fun session() = CustomAppsSession(
            composeTestRule.activity,
            CustomAppsSource(host) {
                reads++
                CustomAppsResult.Visible(listOf(SyncCustomApp("1", "App $reads", 8000, true, true, false, "/")))
            },
            TestScope(io),
            CoroutineDispatchers(io, io, io),
        ).also { io.scheduler.runCurrent() }
        val sessions = MutableStateFlow<CustomAppsSession?>(session())
        openShortcutConsole(sessions = sessions)
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("App 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Terminal").performClick()

        fun reconnect() {
            sessions.value?.close()
            sessions.value = session()
            composeTestRule.waitForIdle()
            io.scheduler.runCurrent()
        }
        reconnect()
        composeTestRule.onNodeWithText("App 1").assertDoesNotExist()
        composeTestRule.onNodeWithText("App 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open apps first on this host").performClick()
        reconnect()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        assertEquals(2, reads)
        sessions.value?.close()
    }

    @Test
    fun customAppsSlowReadCannotTakeOverAfterSelectingTerminal() {
        val io = StandardTestDispatcher()
        val pending = CompletableDeferred<CustomAppsResult>()
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark")) { pending.await() }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        io.scheduler.runCurrent()
        openShortcutConsole(apps = apps)
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Terminal").performClick()
        pending.complete(CustomAppsResult.Visible(listOf(SyncCustomApp("1", "Notebook", 8090, true, true, false, "/"))))
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        composeTestRule.onNodeWithText("Notebook").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Custom Apps").performClick()
        composeTestRule.onNodeWithText("Notebook").assertIsDisplayed()
        apps.close()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-xhdpi-qwerty")
    fun customAppsFirstUseRefreshRetryDetailsAndShortcut() {
        val io = StandardTestDispatcher()
        val account = Host(username = "dev", hostname = "spark-01")
        val example = SyncCustomApp("1", "Example service", 8080, true, false, false, "/")
        val entries = listOf(example, example.copy(id = "2", name = "Training shell", port = 2222, interactive = true, path = "/lab"))
        val responses = listOf(CustomAppsResult.Problem.EMPTY, CustomAppsResult.Problem.DENIED, CustomAppsResult.Visible(entries)).iterator()
        val source = CustomAppsSource(account) { responses.next() }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        io.scheduler.runCurrent()
        openShortcutConsole(apps = apps)
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.requestFocusFromTouch() }
        composeTestRule.onNodeWithTag("title_bar_text_input").performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        composeTestRule.onNodeWithContentDescription("Custom Apps").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Custom Apps").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.onNodeWithText("No apps yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("dev@spark-01").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open apps first on this host").assertIsOn().assertHeightIsAtLeast(48.dp)
        captureApps("first-use")
        composeTestRule.onNodeWithText("Refresh apps").performClick()
        composeTestRule.onNodeWithContentDescription("Refresh apps").assertIsNotEnabled()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Access denied").assertIsDisplayed()
        captureApps("access-denied")
        composeTestRule.onNodeWithText("Try again").performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Example service").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Port 8080").assertIsDisplayed()
        composeTestRule.onNodeWithText("Interactive").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open apps first on this host").performClick().assertIsOff()
        captureApps("populated")
        composeTestRule.onNodeWithText("Training shell").assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.onNodeWithText("/lab").assertIsDisplayed()
        composeTestRule.runOnIdle { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.onNodeWithText("Example service").assertIsDisplayed()
        composeTestRule.runOnIdle { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.onNodeWithText("Custom Apps").assertDoesNotExist()
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed().assertIsFocused()
        composeTestRule.onNodeWithContentDescription("Custom Apps").performClick()
        composeTestRule.onNodeWithText("Example service").assertIsDisplayed()
        apps.close()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-xhdpi-qwerty")
    fun customAppsReviewConflictCopyCloseAndReattach() {
        val io = StandardTestDispatcher()
        val api = SyncCustomApp("1", "Metrics", 8070, true, false, false, "/")
        val web = api.copy(id = "2", name = "Notebook", port = 8090, autoOpen = true, path = "/projects/demo/")
        val other = api.copy(id = "3", name = "Search", port = 8271)
        val binds = mutableListOf<Int>()
        var stops = 0
        val source = AppTunnelSource({ setOf(web.port, other.port) }) { port, alternate ->
            binds.add(port)
            if (alternate) AppTunnel(47892, { true }, { it == null }) { stops++ } else null
        }
        val apps = CustomAppsSession(
            composeTestRule.activity,
            CustomAppsSource(Host(username = "dev", hostname = "spark-01"), source) { CustomAppsResult.Visible(listOf(web, other, api)) },
            TestScope(io),
            CoroutineDispatchers(io, io, io),
        )
        io.scheduler.runCurrent()
        openShortcutConsole(apps = apps)
        composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithTag("terminal").assertDoesNotExist()
        composeTestRule.onNodeWithText("Open").assertIsDisplayed()
        composeTestRule.onNodeWithText("Connect").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unverified").assertIsDisplayed()
        captureApps("services")
        composeTestRule.onNodeWithText("Review").performClick()
        composeTestRule.onNodeWithText("127.0.0.1:8070").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        assertTrue(binds.isEmpty())
        composeTestRule.onNodeWithText("Review").performClick()
        composeTestRule.onAllNodesWithText("Connect").onLast().performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Phone port 8070 unavailable").assertIsDisplayed()
        composeTestRule.onNodeWithText("Use another port").performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("127.0.0.1:47892").assertIsDisplayed()
        composeTestRule.onNodeWithText("127.0.0.1:8070").assertIsDisplayed()
        captureApps("mapping")
        composeTestRule.onNodeWithContentDescription("Copy").performClick()
        io.scheduler.runCurrent()
        composeTestRule.runOnIdle {
            val clipboard = composeTestRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals("127.0.0.1:47892", clipboard.primaryClip?.getItemAt(0)?.text.toString())
        }
        composeTestRule.runOnIdle { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.onNodeWithText("Connected").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unverified").assertIsDisplayed()
        captureApps("connected")
        composeTestRule.onNodeWithText("Metrics").performClick()
        composeTestRule.onNodeWithText("Close tunnel").performClick()
        io.scheduler.runCurrent()
        assertEquals(1, stops)
        composeTestRule.onNodeWithText("Review").performClick()
        composeTestRule.onAllNodesWithText("Connect").onLast().performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Use another port").performClick()
        io.scheduler.runCurrent()
        assertEquals(List(4) { api.port }, binds)
        apps.close()
        io.scheduler.runCurrent()
        assertEquals(2, stops)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h844dp-xhdpi-qwerty")
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun customAppsManagedLaunchStopAndChangedDefinition() {
        val io = StandardTestDispatcher()
        val web = SyncCustomApp("1", "Web viewer", 8080, true, true, false, "/lab", "a".repeat(64))
        val task = web.copy(id = "2", name = "Fetch weights", port = 9000, autoOpen = false)
        var current = web
        var starts = 0
        var stops = 0
        var ready = false
        var ownershipVerified = false
        val browser = mutableListOf<String>()
        val remote = object : ManagedApps {
            override suspend fun inspect(app: SyncCustomApp, launch: UUID?): AppProcess = when {
                launch == null || stops > 0 -> AppProcess.Stopped
                app == task -> AppProcess.Exited(0)
                else -> AppProcess.Running(Claim(launch, 42, 123, 456), ready)
            }

            override suspend fun start(app: SyncCustomApp, revision: String, launch: UUID, previous: UUID?): StartResult {
                if (app == task && previous != null) return StartResult.REFUSED
                starts++
                return StartResult.SENT
            }

            override suspend fun stop(app: SyncCustomApp, revision: String, claim: Claim): Boolean {
                stops++
                return true
            }
        }
        val tunnels = AppTunnelSource({ if (ready && ownershipVerified) setOf(web.port) else emptySet() }) { port, _ ->
            AppTunnel(port, { true }, { ready }) {}
        }
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark-01"), tunnels, remote) {
            CustomAppsResult.Visible(listOf(current, task), revision = "a".repeat(64))
        }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        apps.open()
        io.scheduler.runCurrent()
        composeTestRule.setContent { ConnectBotTheme { CustomAppsScreen(apps, openBrowser = browser::add) {} } }
        fun click(text: String) = composeTestRule.onNodeWithText(text).performClick()
        click("Start")
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Complete").assertIsDisplayed()
        assertTrue(browser.isEmpty())
        captureApps("jobs")
        click("Start")
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("This attempt didn’t start.", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Complete").assertIsDisplayed()
        assertEquals(1, starts)
        captureApps("refused-rerun")
        click("Launch")
        composeTestRule.onNodeWithText("Starting…").assertIsDisplayed()
        io.scheduler.runCurrent()
        captureApps("starting")
        io.scheduler.advanceTimeBy(30_001)
        captureApps("slow")
        ready = true
        click("Check again")
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Unverified service").assertIsDisplayed()
        assertTrue(browser.isEmpty())
        captureApps("ownership-review")
        click("Cancel")
        ownershipVerified = true
        click("Open")
        io.scheduler.runCurrent()
        assertEquals(listOf("http://127.0.0.1:8080/lab"), browser)
        assertEquals(2, starts)
        click("Web viewer")
        composeTestRule.onNodeWithText("Close tunnel").assertIsDisplayed()
        captureApps("details")
        click("Stop on host")
        composeTestRule.onNodeWithText("Stop Web viewer on the host?").assertIsDisplayed()
        composeTestRule.onNodeWithText("including desktop users", substring = true).assertIsDisplayed()
        captureApps("confirm")
        click("Cancel")
        assertEquals(0, stops)
        click("Stop on host")
        composeTestRule.onAllNodesWithText("Stop on host").onLast().performClick()
        io.scheduler.runCurrent()
        assertEquals(1, stops)
        current = web.copy(port = 8081)
        click("Launch")
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Port changed from 8080 to 8081.").assertIsDisplayed()
        captureApps("changed")
        assertEquals(2, starts)
        apps.close()
    }

    @Test
    fun customAppsSwitchDuringFirstBindDiscardsProvisionalTunnel() {
        val io = StandardTestDispatcher()
        val web = SyncCustomApp("1", "Notebook", 8090, true, true, false, "/nested/path")
        val ready = CompletableDeferred<Boolean>()
        val launches = mutableListOf<String>()
        var current = true
        var stops = 0
        val source = AppTunnelSource({ it.toSet() }) { port, _ ->
            AppTunnel(port, { true }, { ready.await() }) { stops++ }
        }
        val apps = CustomAppsSession(
            composeTestRule.activity,
            CustomAppsSource(Host(username = "dev", hostname = "workstation"), source) { CustomAppsResult.Visible(listOf(web)) },
            TestScope(io),
            CoroutineDispatchers(io, io, io),
        )
        apps.open()
        io.scheduler.runCurrent()
        composeTestRule.setContent {
            ConnectBotTheme { CustomAppsScreen(apps, isCurrent = { current }, openBrowser = launches::add) {} }
        }
        composeTestRule.onNodeWithText("Open").performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Checking the service…").assertIsDisplayed()
        // A bridge switch is visible to the view model before the sheet is disposed.
        current = false
        ready.complete(true)
        io.scheduler.runCurrent()
        assertTrue(launches.isEmpty())
        assertTrue(apps.connections.value.isEmpty())
        assertEquals(1, stops)
        apps.close()
    }

    @Test
    fun customAppsAddressClearsRetryForDifferentService() {
        val io = StandardTestDispatcher()
        val web = SyncCustomApp("1", "Notebook", 8090, true, true, false, "/")
        val api = web.copy(id = "2", name = "Metrics", port = 8070, autoOpen = false)
        val source = AppTunnelSource({ it.toSet() }) { port, _ ->
            AppTunnel(port, { true }, { port == api.port }) {}
        }
        val apps = CustomAppsSession(
            composeTestRule.activity,
            CustomAppsSource(Host(username = "dev", hostname = "workstation"), source) { CustomAppsResult.Visible(listOf(web, api)) },
            TestScope(io),
            CoroutineDispatchers(io, io, io),
        )
        apps.open()
        io.scheduler.runCurrent()
        composeTestRule.setContent { ConnectBotTheme { CustomAppsScreen(apps) {} } }
        composeTestRule.onNodeWithText("Connect").performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText("Open").performClick()
        io.scheduler.runCurrent()
        val error = composeTestRule.activity.getString(R.string.custom_apps_failed_endpoint)
        composeTestRule.onNodeWithText(error).assertIsDisplayed()
        composeTestRule.onNodeWithText("Try again").assertIsDisplayed()
        composeTestRule.onNodeWithText("Address").performScrollTo().performClick()
        composeTestRule.onNodeWithText("On this phone").assertExists()
        composeTestRule.onNodeWithText("Try again").assertDoesNotExist()
        composeTestRule.onNodeWithText(error).assertDoesNotExist()
        apps.close()
        io.scheduler.runCurrent()
    }

    @Test
    fun customAppsOneTapBrowserReturnRotationAndLeavingDuringReadiness() {
        val io = StandardTestDispatcher()
        val web = SyncCustomApp("1", "Notebook", 8090, true, true, false, "/nested/path")
        val pending = CompletableDeferred<Boolean>()
        val launches = mutableListOf<String>()
        var checks = 0
        var binds = 0
        val source = AppTunnelSource({ setOf(web.port) }) { port, _ ->
            binds++
            AppTunnel(port, { true }, { if (++checks == 1) true else pending.await() }) {}
        }
        val apps = CustomAppsSession(
            composeTestRule.activity,
            CustomAppsSource(Host(username = "dev", hostname = "workstation"), source) { CustomAppsResult.Visible(listOf(web)) },
            TestScope(io),
            CoroutineDispatchers(io, io, io),
        )
        apps.open()
        io.scheduler.runCurrent()
        val restoration = StateRestorationTester(composeTestRule)
        val visible = mutableStateOf(true)
        var current = true
        restoration.setContent {
            if (visible.value) ConnectBotTheme { CustomAppsScreen(apps, isCurrent = { current }, openBrowser = launches::add) {} }
        }
        composeTestRule.onNodeWithText("Open").performClick()
        io.scheduler.runCurrent()
        assertEquals(listOf("http://127.0.0.1:8090/nested/path"), launches)
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.onNodeWithText("Connected").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open").performClick()
        io.scheduler.runCurrent()
        composeTestRule.onNodeWithText("Checking the service…").assertIsDisplayed()
        current = false
        pending.complete(true)
        io.scheduler.runCurrent()
        assertEquals(1, launches.size)
        assertTrue(apps.connections.value.containsKey(web))
        current = true
        composeTestRule.onNodeWithText("Open").performClick()
        composeTestRule.runOnIdle { visible.value = false }
        composeTestRule.waitForIdle()
        io.scheduler.runCurrent()
        assertEquals(1, binds)
        assertEquals(1, launches.size)
        apps.close()
    }

    @Test
    fun customAppsRotationRestoresDetailsWithinTheLiveConnection() {
        val io = StandardTestDispatcher()
        var reads = 0
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark-01")) {
            reads++
            CustomAppsResult.Visible(listOf(SyncCustomApp("1", "Example service", 8080, true, false, false, "/lab")))
        }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        apps.open()
        io.scheduler.runCurrent()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { ConnectBotTheme { CustomAppsScreen(apps) {} } }
        composeTestRule.onNodeWithText("Example service").performClick()
        composeTestRule.onNodeWithText("/lab").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.onNodeWithText("/lab").assertIsDisplayed()
        assertEquals(1, reads)
        apps.close()
    }

    @Test
    @Config(qualifiers = "w320dp-h560dp-xhdpi", fontScale = 2f)
    fun customAppsBoundsNearLimitNameAndPathBeforeLayout() {
        val fieldSize = SyncCustomAppsReader.MAX_BYTES / 2 - 256
        // The name crosses the display boundary with a surrogate pair.
        val name = "N".repeat(255) + "🚀" + "n".repeat(fieldSize - 257)
        val path = "/" + "p".repeat(fieldSize)
        val sample = requireNotNull(javaClass.getResource("/sync/custom-0.162.0-9.json")).readText()
        val json = sample.replace("Example service", name).replace("8080/", "8080$path")
        val catalogue = SyncCustomAppsReader.read(json.encodeToByteArray()) as SyncCustomApps.Loaded
        val io = StandardTestDispatcher()
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark-01")) { CustomAppsResult.Visible(catalogue.apps) }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        apps.open()
        io.scheduler.runCurrent()
        composeTestRule.setContent { ConnectBotTheme { CustomAppsScreen(apps) {} } }
        val shortName = name.take(255) + "…"
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Port 8080"))
        composeTestRule.onNodeWithContentDescription("Port 8080", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(shortName).assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText(shortName).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Port 8080").assertIsDisplayed()
        composeTestRule.onNodeWithText(path.take(256) + "…").performScrollTo().assertIsDisplayed()
        apps.close()
    }

    @Test
    @Config(qualifiers = "w320dp-h560dp-xhdpi", fontScale = 2f)
    fun customAppsNarrowScreenKeepsListPosition() {
        val io = StandardTestDispatcher()
        val entries = List(30) { SyncCustomApp("$it", "App $it", 8000 + it, true, true, false, "/lab") }
        val source = CustomAppsSource(Host(username = "dev", hostname = "spark-01")) { CustomAppsResult.Visible(entries) }
        val apps = CustomAppsSession(composeTestRule.activity, source, TestScope(io), CoroutineDispatchers(io, io, io))
        io.scheduler.runCurrent()
        openShortcutConsole(apps = apps)
        composeTestRule.waitForIdle()
        io.scheduler.runCurrent()
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("App 25"))
        composeTestRule.onNodeWithText("App 25").performClick()
        composeTestRule.runOnIdle { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.onNodeWithText("App 25").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Terminal").performClick()
        composeTestRule.onNodeWithContentDescription("Custom Apps").performClick()
        composeTestRule.onNodeWithText("App 25").assertIsDisplayed()
        apps.close()
    }

    private fun pressConsoleKey(keyCode: Int, metaState: Int = 0) {
        composeTestRule.runOnIdle {
            val activity: Activity = composeTestRule.activity
            activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
            activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState))
        }
    }

    @Test
    fun volumeFontBindingsSurviveLegacyOptOutOnAssignedProfile() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        prefs.edit()
            .putBoolean(PreferenceConstants.KEY_ALWAYS_VISIBLE, false)
            .putBoolean("volumefont", false)
            .putString(VolumeButton.UP.preferenceKey, VolumeButton.UP.fontSizeAction.encode())
            .putString(VolumeButton.DOWN.preferenceKey, VolumeButton.DOWN.fontSizeAction.encode())
            .commit()
        prefs.migrateVolumeKeys()
        assertFalse(prefs.contains("volumefont"))
        val bridge = openShortcutConsole(UUID(0, 2))
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_UP)
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_DOWN)
        org.mockito.Mockito.verify(bridge).increaseFontSize()
        org.mockito.Mockito.verify(bridge).decreaseFontSize()
    }

    @Test
    fun volumeButtonsPreserveCustomBindingWhenMigratingLegacyOptOut() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        prefs.edit()
            .putBoolean("volumefont", false)
            .putString(VolumeButton.UP.preferenceKey, VolumeButton.UP.fontSizeAction.encode())
            .commit()
        prefs.migrateVolumeKeys()
        val bridge = openShortcutConsole(UUID(0, 2))
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_UP)
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_DOWN)
        org.mockito.Mockito.verify(bridge).increaseFontSize()
        org.mockito.Mockito.verify(bridge, org.mockito.Mockito.never()).decreaseFontSize()
    }

    @Test
    fun volumeButtonsStillResizeWhenTitleBarHasKeyboardFocus() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        prefs.edit().putBoolean(PreferenceConstants.TITLEBARHIDE, false).commit()
        val bridge = openShortcutConsole(UUID(0, 2))
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_UP)
        org.mockito.Mockito.verify(bridge).increaseFontSize()
        // Leave touch mode so that a toolbar button can take keyboard focus.
        composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.requestFocusFromTouch() }
        composeTestRule.onNodeWithTag("title_bar_text_input")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        pressConsoleKey(KeyEvent.KEYCODE_VOLUME_UP)
        org.mockito.Mockito.verify(bridge, org.mockito.Mockito.times(2)).increaseFontSize()
    }

    @Test
    fun consoleShortcutsFollowTitleBarFocusAndRespectPromptsAndDialogs() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        prefs.edit().putBoolean(PreferenceConstants.TITLEBARHIDE, false).commit()
        val prompt = MutableStateFlow<PromptRequest?>(null)
        val prompts = mock(PromptManager::class.java)
        `when`(prompts.promptState).thenReturn(prompt)
        val bridge = openShortcutConsole(prompts = prompts)
        val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        val clipboard = checkNotNull(composeTestRule.activity.getSystemService(ClipboardManager::class.java))
        composeTestRule.runOnIdle {
            clipboard.setPrimaryClip(ClipData.newPlainText("test", "terminal paste"))
            composeTestRule.activity.window.decorView.requestFocusFromTouch()
        }
        val textInput = composeTestRule.onNodeWithTag("title_bar_text_input")
        textInput.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        pressConsoleKey(KeyEvent.KEYCODE_EQUALS, ctrlShift)
        pressConsoleKey(KeyEvent.KEYCODE_V, ctrlShift)
        org.mockito.Mockito.verify(bridge).increaseFontSize()
        org.mockito.Mockito.verify(bridge).injectString("terminal paste")

        fun assertShortcutsBlocked() {
            pressConsoleKey(KeyEvent.KEYCODE_MINUS, ctrlShift)
            pressConsoleKey(KeyEvent.KEYCODE_VOLUME_DOWN)
            pressConsoleKey(KeyEvent.KEYCODE_V, ctrlShift)
            org.mockito.Mockito.verify(bridge, org.mockito.Mockito.never()).decreaseFontSize()
            org.mockito.Mockito.verify(bridge).injectString("terminal paste")
        }

        composeTestRule.runOnIdle { prompt.value = PromptRequest.BooleanPrompt(null, "Accept host key?") }
        composeTestRule.onNodeWithText("Accept host key?").assertIsDisplayed()
        assertShortcutsBlocked()
        composeTestRule.runOnIdle { prompt.value = null }
        textInput.performClick()
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.terminal_text_input_dialog_title)).assertIsDisplayed()
        assertShortcutsBlocked()
    }

    @Test
    fun volumeBindingsFollowPreferenceChangesInTheOpenConsole() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        val ctrl = VolumeKeyAction.Preset.CTRL
        val tab = VolumeKeyAction.Key("tab", listOf("shift"))
        prefs.edit().putString(VolumeButton.UP.preferenceKey, ctrl.encode()).putString(VolumeButton.DOWN.preferenceKey, tab.encode()).commit()

        val bridge = openShortcutConsole()
        val keyHandler = bridge.keyHandler
        composeTestRule.onNodeWithTag("terminal").performKeyInput {
            keyDown(Key.VolumeUp)
            keyUp(Key.VolumeUp)
            keyDown(Key.VolumeDown)
            keyUp(Key.VolumeDown)
        }
        assertTrue(keyHandler.isCtrlActive())
        org.mockito.Mockito.verify(bridge).sendConfiguredKey("tab", tab.encode())

        composeTestRule.runOnIdle {
            prefs.edit()
                .putString(VolumeButton.UP.preferenceKey, VolumeKeyAction.Preset.SYSTEM_VOLUME.encode())
                .putString(VolumeButton.DOWN.preferenceKey, VolumeKeyAction.Preset.DECREASE_FONT_SIZE.encode())
                .apply()
        }
        composeTestRule.onNodeWithTag("terminal").performKeyInput {
            keyDown(Key.VolumeUp)
            keyUp(Key.VolumeUp)
            keyDown(Key.VolumeDown)
            keyUp(Key.VolumeDown)
        }
        org.mockito.Mockito.verify(bridge, org.mockito.Mockito.never()).increaseFontSize()
        org.mockito.Mockito.verify(bridge).decreaseFontSize()
    }

    @Test
    fun fontSizeShortcutRefreshesNoticeAndSavesCapturedProfile() {
        val profile = TerminalBridge.ActiveProfile(EntityIds.DEFAULT_PROFILE, EntityIds.DEFAULT_PROFILE)
        val size = MutableStateFlow(14f)
        val activeProfile = MutableStateFlow<TerminalBridge.ActiveProfile?>(profile)
        val emulator = TerminalEmulatorFactory.create()
        val dimensions = MutableStateFlow<TerminalDimensions?>(emulator.dimensions)
        val bridge = mockTerminalBridge()
        `when`(bridge.host).thenReturn(Host(id = UUID(0, 1), nickname = "first"))
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.fontSizeFlow).thenReturn(size)
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.activeProfile).thenReturn(activeProfile)
        `when`(bridge.terminalDimensions).thenReturn(dimensions)
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Delete))
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        `when`(bridge.promptManager).thenReturn(PromptManager())
        `when`(bridge.keyHandler).thenReturn(TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator)))
        org.mockito.Mockito.doAnswer {
            size.value += 2f
            null
        }.`when`(bridge).increaseFontSize()

        val state = MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(state)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        runBlocking { `when`(viewModel.saveFontSize(bridge, profile, 18)).thenReturn(true) }
        setContent(mockConsoleViewModel = viewModel)
        navigateToConsoleScreen(bridge.host.id)
        composeTestRule.onNodeWithTag("terminal").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertDoesNotExist()
        composeTestRule.mainClock.autoAdvance = false
        try {
            composeTestRule.onNodeWithTag("terminal").performKeyInput {
                keyDown(Key.VolumeUp)
                keyUp(Key.VolumeUp)
            }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertIsDisplayed()
            composeTestRule.mainClock.advanceTimeBy(4_000)
            composeTestRule.onNodeWithTag("terminal").performKeyInput {
                keyDown(Key.VolumeUp)
                keyUp(Key.VolumeUp)
            }
            composeTestRule.mainClock.advanceTimeBy(2_000)
            val resized = emulator.dimensions.copy(rows = 30, columns = 100)
            composeTestRule.runOnIdle { dimensions.value = resized }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithText(
                composeTestRule.activity.getString(R.string.console_font_size_dimensions, 18, 100, 30),
            ).assertIsDisplayed()
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).performClick()
            composeTestRule.waitForIdle()
            runBlocking { org.mockito.Mockito.verify(viewModel).saveFontSize(bridge, profile, 18) }

            composeTestRule.onNodeWithTag("terminal").performKeyInput {
                keyDown(Key.VolumeUp)
                keyUp(Key.VolumeUp)
            }
            composeTestRule.mainClock.advanceTimeBy(5_200)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertDoesNotExist()

            composeTestRule.onNodeWithTag("terminal").performKeyInput {
                keyDown(Key.VolumeUp)
                keyUp(Key.VolumeUp)
            }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertIsDisplayed()
            composeTestRule.runOnIdle { activeProfile.value = TerminalBridge.ActiveProfile(UUID(0, 2), UUID(0, 2)) }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertDoesNotExist()

            composeTestRule.onNodeWithTag("terminal").performKeyInput {
                keyDown(Key.VolumeUp)
                keyUp(Key.VolumeUp)
            }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertIsDisplayed()
            val other = mockTerminalBridge()
            `when`(other.host).thenReturn(Host(id = UUID(0, 2), nickname = "second"))
            `when`(other.terminalEmulator).thenReturn(emulator)
            `when`(other.fontSizeFlow).thenReturn(MutableStateFlow(10f))
            `when`(other.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
            `when`(other.activeProfile).thenReturn(MutableStateFlow(profile))
            `when`(other.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Delete))
            `when`(other.transportMessages).thenReturn(MutableSharedFlow())
            `when`(other.keyboardErrors).thenReturn(MutableSharedFlow())
            `when`(other.promptManager).thenReturn(PromptManager())
            `when`(other.keyHandler).thenReturn(TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator)))
            composeTestRule.runOnIdle {
                state.value = ConsoleUiState(bridges = listOf(bridge, other), currentBridgeIndex = 1, isLoading = false)
            }
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertDoesNotExist()
        } finally {
            composeTestRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun fontSizeNoticeShowsDimensionsAndSavesOnlyOnAction() {
        val dimensions = TerminalEmulatorFactory.create().dimensions
        val currentDimensions = mutableStateOf(dimensions)
        var saved = false
        composeTestRule.setContent {
            ConnectBotTheme {
                FontSizeNotice(size = 14, dimensions = currentDimensions.value, canSave = true, onSave = { saved = true })
            }
        }

        val message = composeTestRule.activity.getString(
            R.string.console_font_size_dimensions,
            14,
            dimensions.columns,
            dimensions.rows,
        )
        composeTestRule.onNodeWithText(message).assertIsDisplayed()
        val resized = dimensions.copy(rows = 30, columns = 100)
        composeTestRule.runOnIdle { currentDimensions.value = resized }
        composeTestRule.onNodeWithText(
            composeTestRule.activity.getString(R.string.console_font_size_dimensions, 14, 100, 30),
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.console_font_size_shared_profile)).assertIsDisplayed()
        assertFalse(saved)
        composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).performClick()
        assertTrue(saved)
    }

    @Test
    fun fontSizeNoticeCannotSaveWithoutAProfile() {
        composeTestRule.setContent {
            ConnectBotTheme {
                FontSizeNotice(size = 14, dimensions = null, canSave = false, onSave = {})
            }
        }
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.console_font_size_current, 14)).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(composeTestRule.activity.getString(R.string.console_font_size_save_description)).assertIsNotEnabled()
    }

    @Test
    fun sessionPicker_sameHostInTwoSessions_rendersAndSelectsEachSession() {
        val first = mockTerminalBridge()
        val second = mockTerminalBridge()
        val host = Host(id = UUID(0, 1), nickname = "Original session")
        `when`(first.host).thenReturn(host)
        `when`(second.host).thenReturn(host.copy(nickname = "Updated session"))
        var selectedIndex = -1

        composeTestRule.setContent {
            ConnectBotTheme {
                SessionPickerDialog(
                    bridges = listOf(first, second),
                    currentBridgeIndex = 0,
                    onDismiss = {},
                    onSelectBridge = { selectedIndex = it },
                )
            }
        }

        composeTestRule.onNodeWithText("\u2022 Original session").assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertEquals(0, selectedIndex) }
        composeTestRule.onNodeWithText("Updated session").assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertEquals(1, selectedIndex) }
    }

    @Test
    fun notificationNavigation_switchesSessionsWithoutReusingTheirViewModelEntry() {
        composeTestRule.setContent {
            val context = LocalContext.current
            navController = remember {
                TestNavHostController(context).apply {
                    navigatorProvider.addNavigator(ComposeNavigator())
                }
            }
            NavHost(navController, startDestination = "start") {
                composable("start") {}
                composable("console/{hostId}", arguments = listOf(navArgument("hostId") { type = NavType.StringType })) {}
            }
        }
        composeTestRule.runOnIdle {
            navController.navigateToConsole(EntityIds.NONE)
            val firstEntry = navController.currentBackStackEntry!!.id
            navController.navigateToConsole(UUID(0, -2))
            val secondEntry = navController.currentBackStackEntry!!.id
            assertFalse(firstEntry == secondEntry)
            assertEquals(UUID(0, -2).toString(), navController.currentBackStackEntry!!.arguments!!.getString("hostId"))
            navController.navigateToConsole(UUID(0, -2))
            assertEquals(secondEntry, navController.currentBackStackEntry!!.id)
            navController.popBackStack()
            assertEquals(firstEntry, navController.currentBackStackEntry!!.id)
        }
    }

    @Test
    fun consoleScreen_remoteDisconnect_showsReconnectAfterBridgeStateChanges() {
        val bridge = mockTerminalBridge()
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        val host = Host(id = UUID(0, 1), nickname = "test-host")
        val emulator = TerminalEmulatorFactory.create()
        `when`(bridge.host).thenReturn(host)
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Backspace))
        `when`(bridge.promptManager).thenReturn(PromptManager())
        val keyHandler = TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator))
        `when`(bridge.keyHandler).thenReturn(keyHandler)
        `when`(bridge.isDisconnected).thenReturn(false)
        `when`(bridge.isConnecting).thenReturn(false)
        val states = MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(states)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        setContent(mockConsoleViewModel = viewModel)
        navigateToConsoleScreen(UUID(0, 1))

        val reconnect = composeTestRule.activity.getString(R.string.console_menu_reconnect)
        composeTestRule.onNodeWithText(reconnect).assertDoesNotExist()
        composeTestRule.runOnUiThread {
            `when`(bridge.isDisconnected).thenReturn(true)
            `when`(bridge.lostAppTunnels).thenReturn(true)
            `when`(bridge.disconnectReason).thenReturn(DisconnectReason.REMOTE_EOF)
            states.value = states.value.copy(revision = states.value.revision + 1)
        }
        val lost = composeTestRule.activity.getString(R.string.custom_apps_lost)
        composeTestRule.onNodeWithText(lost).assertIsDisplayed()
        composeTestRule.onNodeWithText(reconnect).assertIsDisplayed()

        composeTestRule.runOnUiThread {
            `when`(bridge.isConnecting).thenReturn(true)
            states.value = states.value.copy(revision = states.value.revision + 1)
        }
        composeTestRule.onNodeWithText(reconnect).assertDoesNotExist()
        composeTestRule.onNodeWithText(lost).assertDoesNotExist()
    }

    @Test
    fun consoleScreen_fido2Failure_keepsDetailsVisibleUntilReconnect() {
        val bridge = mockTerminalBridge()
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        val host = Host(id = UUID(0, 1), nickname = "test-host")
        val emulator = TerminalEmulatorFactory.create()
        `when`(bridge.host).thenReturn(host)
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Backspace))
        `when`(bridge.promptManager).thenReturn(PromptManager())
        val keyHandler = TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator))
        `when`(bridge.keyHandler).thenReturn(keyHandler)
        `when`(bridge.isDisconnected).thenReturn(false)
        `when`(bridge.isConnecting).thenReturn(false)
        val states = MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(states)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        setContent(mockConsoleViewModel = viewModel)
        navigateToConsoleScreen(UUID(0, 1))

        val reconnect = composeTestRule.activity.getString(R.string.console_menu_reconnect)
        composeTestRule.onNodeWithText(reconnect).assertDoesNotExist()
        composeTestRule.runOnUiThread {
            `when`(bridge.isDisconnected).thenReturn(true)
            `when`(bridge.disconnectReason).thenReturn(DisconnectReason.IO_ERROR)
            `when`(bridge.authenticationFailure).thenReturn("FIDO2 PIN is invalid. 2 attempts remaining.")
            states.value = states.value.copy(revision = states.value.revision + 1)
        }
        composeTestRule.onNodeWithText(reconnect).assertIsDisplayed()
        val title = composeTestRule.activity.getString(R.string.console_authentication_failed_title)
        composeTestRule.onNodeWithText(title).assertIsDisplayed()
        val detail = "FIDO2 PIN is invalid. 2 attempts remaining."
        composeTestRule.onNodeWithText(detail).assertIsDisplayed()
        composeTestRule.mainClock.advanceTimeBy(10_000)
        composeTestRule.onNodeWithText(detail).assertIsDisplayed()

        composeTestRule.runOnUiThread {
            `when`(bridge.isConnecting).thenReturn(true)
            states.value = states.value.copy(revision = states.value.revision + 1)
        }
        composeTestRule.onNodeWithText(reconnect).assertDoesNotExist()
        composeTestRule.onNodeWithText(detail).assertDoesNotExist()
    }

    @Test
    fun consoleScreen_emptyOnEntry_returnsToHostList() {
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(ConsoleUiState(isLoading = false)))
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        setContent(mockConsoleViewModel = viewModel)
        navigateToConsoleScreen()

        composeTestRule.onNodeWithText("Host list").assertIsDisplayed()
        composeTestRule.runOnIdle {
            assertEquals("start", navController.currentDestination?.route)
        }
    }

    @Test
    fun consoleScreen_disconnectInBackground_navigatesAfterResumeDispatch() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val states = MutableStateFlow(ConsoleUiState())
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(states)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        var dispatchingResume = false
        var backCount = 0
        composeTestRule.runOnUiThread {
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        setContent(
            mockConsoleViewModel = viewModel,
            lifecycleOwner = owner,
            onAutomaticBack = {
                assertFalse("Navigation must run after lifecycle dispatch", dispatchingResume)
                backCount++
            },
        )
        navigateToConsoleScreen()
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread {
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            states.value = ConsoleUiState(isLoading = false)
        }
        composeTestRule.runOnIdle {
            assertEquals(0, backCount)
            assertEquals("console/{hostId}", navController.currentDestination?.route)
        }
        composeTestRule.runOnUiThread {
            dispatchingResume = true
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            dispatchingResume = false
        }
        composeTestRule.onNodeWithText("Host list").assertIsDisplayed()
        composeTestRule.runOnIdle {
            assertEquals(1, backCount)
            assertEquals("start", navController.currentDestination?.route)
        }
    }

    @Test
    fun consoleScreen_doesNotWarnAboutConnectionsWhenAlertsAreOff() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PreferenceConstants.CONNECTION_ALERTS, false)
            .putBoolean(PreferenceConstants.NOTIFICATION_PERMISSION_DENIED, true)
            .commit()
        setContent()
        navigateToConsoleScreen()
        composeTestRule.onNodeWithText("Connection may drop in background").assertDoesNotExist()
    }

    @Test
    fun consoleScreen_hidesTopAppBar_whenPreferenceSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PreferenceConstants.TITLEBARHIDE, true)
            .commit()

        setContent()
        navigateToConsoleScreen()

        composeTestRule.onNodeWithTag("top_app_bar").assertIsNotDisplayed()
    }

    @Test
    fun consoleScreen_displaysTopAppBarByDefault() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule
            .onNodeWithTag("top_app_bar")
            .assertIsDisplayed()
    }

    @Test
    fun consoleScreen_displaysBackButton() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule
            .onNodeWithContentDescription("Back")
            .assertIsDisplayed()
    }

    @Test
    fun consoleScreen_backButtonNavigatesUp() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule
            .onNodeWithContentDescription("Back")
            .performClick()

        composeTestRule.runOnIdle {
            assertTrue(navController.currentBackStackEntry?.destination?.route == "start")
        }
    }

    private class RecordingKeyboardController : SoftwareKeyboardController {
        var visible = false
        override fun show() {
            visible = true
        }
        override fun hide() {
            visible = false
        }
    }

    @Test
    fun consoleScreen_backButtonHidesKeyboardBeforeNavigating() {
        val keyboard = RecordingKeyboardController()
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(ConsoleUiState()))
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        var navigationCount = 0
        setContent(
            mockConsoleViewModel = viewModel,
            keyboardController = keyboard,
            onAutomaticBack = {
                assertFalse("Hide the keyboard before leaving the console", keyboard.visible)
                navigationCount++
            },
        )
        navigateToConsoleScreen()
        composeTestRule.runOnIdle { keyboard.show() }
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText("Host list").assertIsDisplayed()
        composeTestRule.runOnIdle { assertEquals(1, navigationCount) }
    }

    @Test
    fun consoleScreen_lastSessionClosedHidesKeyboardBeforeNavigating() {
        val keyboard = RecordingKeyboardController()
        val states = MutableStateFlow(ConsoleUiState())
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(states)
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        var navigationCount = 0
        setContent(
            mockConsoleViewModel = viewModel,
            keyboardController = keyboard,
            onAutomaticBack = {
                assertFalse("Hide the keyboard before leaving the console", keyboard.visible)
                navigationCount++
            },
        )
        navigateToConsoleScreen()
        composeTestRule.runOnIdle {
            keyboard.show()
            states.value = ConsoleUiState(isLoading = false)
        }
        composeTestRule.onNodeWithText("Host list").assertIsDisplayed()
        composeTestRule.runOnIdle { assertEquals(1, navigationCount) }
    }

    @Test
    fun autoHiddenKeyboardStaysHiddenAfterScrollRegionDisposal() {
        PreferenceManager.getDefaultSharedPreferences(composeTestRule.activity)
            .edit().putBoolean(PreferenceConstants.KEY_ALWAYS_VISIBLE, false).commit()
        val layout = KeyboardLayout(name = "Auto-hide test", fitToWidth = true)
        val item = KeyboardItem(layoutId = layout.id, target = "escape")
        val previousDefault = runBlocking {
            val original = keyboardRepository.configuration.first { it.layouts.isNotEmpty() }.settings?.defaultLayoutId
            keyboardRepository.save(layout, listOf(item))
            keyboardRepository.setDefault(layout.id)
            original
        }
        val bridge = mockTerminalBridge()
        val emulator = TerminalEmulatorFactory.create()
        `when`(bridge.host).thenReturn(Host(isTemporary = true, nickname = "Text input"))
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Backspace))
        `when`(bridge.promptManager).thenReturn(PromptManager())
        `when`(bridge.keyHandler).thenReturn(TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator)))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false)))
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        try {
            setContent(mockConsoleViewModel = viewModel)
            composeTestRule.mainClock.autoAdvance = false
            navigateToConsoleScreen(bridge.host.id)
            composeTestRule.waitUntil(5000) {
                composeTestRule.mainClock.advanceTimeByFrame()
                composeTestRule.onAllNodesWithTag("keyboard_button_${item.id}").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.mainClock.advanceTimeBy(500)
            composeTestRule.onNodeWithTag("keyboard_button_${item.id}").assertIsDisplayed()
            // Include the timeout and exit transition, then check another timeout period.
            repeat(2) {
                composeTestRule.mainClock.advanceTimeBy(6000)
                composeTestRule.waitForIdle()
                composeTestRule.onNodeWithTag("keyboard_button_${item.id}").assertDoesNotExist()
            }
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            runBlocking {
                if (previousDefault != null) keyboardRepository.setDefault(previousDefault)
                keyboardRepository.deleteLayout(layout.id)
            }
        }
    }

    @Test
    fun customKeyboardTextInputButtonOpensExistingDialog() {
        val layout = KeyboardLayout(name = "Optional text input")
        val item = KeyboardItem(layoutId = layout.id, kind = "app", target = "text_input")
        val previousDefault = runBlocking {
            val original = keyboardRepository.configuration.first { it.layouts.isNotEmpty() }.settings?.defaultLayoutId
            keyboardRepository.save(layout, listOf(item))
            keyboardRepository.setDefault(layout.id)
            original
        }
        val bridge = mockTerminalBridge()
        val emulator = TerminalEmulatorFactory.create()
        `when`(bridge.host).thenReturn(Host(isTemporary = true, nickname = "Text input"))
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Backspace))
        `when`(bridge.promptManager).thenReturn(PromptManager())
        `when`(bridge.keyHandler).thenReturn(TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator)))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false)))
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        try {
            setContent(mockConsoleViewModel = viewModel)
            navigateToConsoleScreen(bridge.host.id)
            composeTestRule.waitUntil(5000) {
                composeTestRule.onAllNodesWithTag("keyboard_button_${item.id}").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("keyboard_button_${item.id}").performClick()
            composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.terminal_text_input_dialog_label)).assertIsDisplayed()
        } finally {
            runBlocking {
                if (previousDefault != null) keyboardRepository.setDefault(previousDefault)
                keyboardRepository.deleteLayout(layout.id)
            }
        }
    }

    @Test
    fun consoleScreen_displaysTitleBarTextInputButton() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule
            .onNodeWithTag("title_bar_text_input")
            .assertIsDisplayed()
    }

    @Test
    fun consoleScreen_displaysPasteButton() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule
            .onNodeWithContentDescription("Paste")
            .assertIsDisplayed()
    }

    @Test
    @Ignore("rotation is disabled until stability is addressed")
    fun consoleScreen_setsLandscapeOrientation_whenPreferenceSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(
            PreferenceConstants.ROTATION,
            PreferenceConstants.ROTATION_LANDSCAPE,
        ).commit()

        setContent()
        navigateToConsoleScreen()

        composeTestRule.runOnIdle {
            assertEquals(SCREEN_ORIENTATION_LANDSCAPE, composeTestRule.activity.requestedOrientation)
        }
    }

    @Test
    @Ignore("rotation is disabled until stability is addressed")
    fun consoleScreen_setsPortraitOrientation_whenPreferenceSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(
            PreferenceConstants.ROTATION,
            PreferenceConstants.ROTATION_PORTRAIT,
        ).commit()

        setContent()
        navigateToConsoleScreen()

        composeTestRule.runOnIdle {
            assertEquals(SCREEN_ORIENTATION_PORTRAIT, composeTestRule.activity.requestedOrientation)
        }
    }

    @Test
    @Ignore("rotation is disabled until stability is addressed")
    fun consoleScreen_setsSensorOrientation_whenAutoPreferenceSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(
            PreferenceConstants.ROTATION,
            PreferenceConstants.ROTATION_AUTO,
        ).commit()

        setContent()
        navigateToConsoleScreen()

        composeTestRule.runOnIdle {
            assertEquals(SCREEN_ORIENTATION_SENSOR, composeTestRule.activity.requestedOrientation)
        }
    }

    @Test
    @Ignore("rotation is disabled until stability is addressed")
    fun consoleScreen_setsPortraitOrientation_whenDefaultPreferenceAndNoHardwareKeyboard() {
        setContent()
        navigateToConsoleScreen()

        composeTestRule.runOnIdle {
            assertEquals(SCREEN_ORIENTATION_PORTRAIT, composeTestRule.activity.requestedOrientation)
        }
    }

    @Test
    @Ignore("rotation is disabled until stability is addressed")
    fun consoleScreen_restoresOriginalOrientation_onNavigateBack() {
        // Set an initial orientation that's different from what ConsoleScreen might set
        composeTestRule.runOnUiThread {
            composeTestRule.activity.requestedOrientation = SCREEN_ORIENTATION_BEHIND
        }

        setContent()
        navigateToConsoleScreen()

        // Verify orientation changed
        composeTestRule.runOnIdle {
            // Default rotation is portrait (without keyboard in tests)
            assertEquals(SCREEN_ORIENTATION_PORTRAIT, composeTestRule.activity.requestedOrientation)
        }

        // Navigate back
        composeTestRule
            .onNodeWithContentDescription("Back")
            .performClick()

        // Verify orientation restored
        composeTestRule.runOnIdle {
            assertEquals(SCREEN_ORIENTATION_BEHIND, composeTestRule.activity.requestedOrientation)
        }
    }

    @Test
    fun consoleScreen_keepsScreenAwake_whenPreferenceEnabledAndConnectionActive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PreferenceConstants.KEEP_ALIVE, true)
            .commit()

        val mockViewModel = mock(ConsoleViewModel::class.java)
        val mockBridge = mockTerminalBridge()
        `when`(mockBridge.isDisconnected).thenReturn(false)

        val uiStateFlow = MutableStateFlow(
            ConsoleUiState(
                bridges = listOf(mockBridge),
                currentBridgeIndex = 0,
                isLoading = true,
            ),
        )
        val networkStatusMessages = MutableSharedFlow<String>()

        `when`(mockViewModel.uiState).thenReturn(uiStateFlow)
        `when`(mockViewModel.networkStatusMessages).thenReturn(networkStatusMessages)

        setContent(mockConsoleViewModel = mockViewModel)
        navigateToConsoleScreen(hostId = UUID(0, 1))

        composeTestRule.runOnIdle {
            val rootLayout = composeTestRule.activity.findViewById<View>(android.R.id.content)
            assertTrue("Screen should be kept awake", hasKeepScreenOn(rootLayout))
        }
    }

    @Test
    fun consoleScreen_doesNotKeepScreenAwake_whenPreferenceDisabled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PreferenceConstants.KEEP_ALIVE, false)
            .commit()

        val mockViewModel = mock(ConsoleViewModel::class.java)
        val mockBridge = mockTerminalBridge()
        `when`(mockBridge.isDisconnected).thenReturn(false)

        val uiStateFlow = MutableStateFlow(
            ConsoleUiState(
                bridges = listOf(mockBridge),
                currentBridgeIndex = 0,
                isLoading = true,
            ),
        )
        val networkStatusMessages = MutableSharedFlow<String>()

        `when`(mockViewModel.uiState).thenReturn(uiStateFlow)
        `when`(mockViewModel.networkStatusMessages).thenReturn(networkStatusMessages)

        setContent(mockConsoleViewModel = mockViewModel)
        navigateToConsoleScreen(hostId = UUID(0, 1))

        composeTestRule.runOnIdle {
            val rootLayout = composeTestRule.activity.findViewById<View>(android.R.id.content)
            assertFalse("Screen should not be kept awake when preference is disabled", hasKeepScreenOn(rootLayout))
        }
    }

    @Test
    fun consoleScreen_doesNotKeepScreenAwake_whenDisconnected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PreferenceConstants.KEEP_ALIVE, true)
            .commit()

        val mockViewModel = mock(ConsoleViewModel::class.java)
        val mockBridge = mockTerminalBridge()
        `when`(mockBridge.isDisconnected).thenReturn(true)

        val uiStateFlow = MutableStateFlow(
            ConsoleUiState(
                bridges = listOf(mockBridge),
                currentBridgeIndex = 0,
                isLoading = true,
            ),
        )
        val networkStatusMessages = MutableSharedFlow<String>()

        `when`(mockViewModel.uiState).thenReturn(uiStateFlow)
        `when`(mockViewModel.networkStatusMessages).thenReturn(networkStatusMessages)

        setContent(mockConsoleViewModel = mockViewModel)
        navigateToConsoleScreen(hostId = UUID(0, 1))

        composeTestRule.runOnIdle {
            val rootLayout = composeTestRule.activity.findViewById<View>(android.R.id.content)
            assertFalse("Screen should not be kept awake when disconnected", hasKeepScreenOn(rootLayout))
        }
    }

    private fun hasKeepScreenOn(view: View): Boolean {
        if (view.keepScreenOn) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasKeepScreenOn(view.getChildAt(i))) return true
            }
        }
        return false
    }

    @Test
    fun consoleScreen_connectionInfoMenu_opensAndDismissesPanel() {
        val bridge = mockTerminalBridge()
        `when`(bridge.transportMessages).thenReturn(MutableSharedFlow())
        `when`(bridge.keyboardErrors).thenReturn(MutableSharedFlow())
        val host = Host(id = UUID(0, 1), nickname = "test-host", hostname = "server.example")
        val emulator = TerminalEmulatorFactory.create()
        `when`(bridge.host).thenReturn(host)
        `when`(bridge.terminalEmulator).thenReturn(emulator)
        `when`(bridge.fontSizeFlow).thenReturn(MutableStateFlow(14f))
        `when`(bridge.fontWeightFlow).thenReturn(MutableStateFlow(TerminalFontWeight.NORMAL))
        `when`(bridge.delKeyModeFlow).thenReturn(MutableStateFlow(DelKeyMode.Backspace))
        `when`(bridge.promptManager).thenReturn(PromptManager())
        `when`(bridge.keyHandler).thenReturn(TerminalKeyListener(TerminalEmulatorKeyDispatcher(emulator)))
        val viewModel = mock(ConsoleViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(ConsoleUiState(bridges = listOf(bridge), isLoading = false)))
        `when`(viewModel.networkStatusMessages).thenReturn(MutableSharedFlow())
        `when`(viewModel.connectionDetails()).thenReturn(
            org.connectbot.ui.screens.console.ConnectionDetails(host, org.connectbot.ui.screens.console.ConnectionStatus.CONNECTED, null, null),
        )
        setContent(mockConsoleViewModel = viewModel)
        navigateToConsoleScreen(UUID(0, 1))
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.button_more_options)).performClick()
        composeTestRule.onNodeWithText(context.getString(R.string.console_menu_connection_info)).performClick()
        composeTestRule.onNodeWithText("server.example").assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.button_close)).performClick()
        composeTestRule.onNodeWithText("server.example").assertDoesNotExist()
    }
}
