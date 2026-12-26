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

import kotlinx.coroutines.test.runTest
import org.connectbot.data.SyncCustomApp
import org.connectbot.data.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID

class ManagedAppsTest {
    @get:Rule
    val files = TemporaryFolder()
    private val app = SyncCustomApp("opaque", "unsafe\$(pwd)", 39232, true, true, false, "/unsafe", "a".repeat(64))
    private val launch = UUID.randomUUID()

    @Test
    fun redeployAfterValidationCannotSubstituteScriptOrHelper() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        val home = files.newFolder("deployment")
        val base = home.resolve("NVIDIA/Sync")
        val helper = base.resolve("bin/nvsync-managed-port.sh")
        val config = base.resolve("config/custom.json")
        val out = base.resolve("logs/scripts/port-${app.port}.out")
        val script = base.resolve("bin/scripts/port-${app.port}.bash")
        listOf(helper, config, out, script).forEach { it.parentFile!!.mkdirs() }
        config.writeText("[]")
        // A local test double echoes the exact bytes passed to the helper.
        // Neither the synthetic script nor the replacement needs to be executed.
        val original = $$"""
            if [ "$1" = start-background ]; then
                shift
                exec bash "$0" wrapper "$@"
            fi
            cat "$2" > "$4"
        """.trimIndent()
        val bytes = "reviewed".encodeToByteArray()
        val entry = app.copy(scriptDigest = bytes.sha256())
        val command = managedCommand(entry, config.readBytes().sha256(), start = launch)
            .replace(SYNC_HELPER_0162, original.encodeToByteArray().sha256())
        for (swap in listOf("script", "helper")) {
            out.writeText("no output")
            script.writeBytes(bytes)
            helper.writeText(original)
            val target = if (swap == "script") script else helper
            target.resolveSibling("replacement").writeText(if (swap == "script") "new script" else "echo replaced > \"\$4\"")
            val hook = "    invoke(\"start-background\","
            val racing = command.replace(hook, "    os.replace($swap.with_name(\"replacement\"), $swap)\n$hook")
            val process = ProcessBuilder("sh", "-c", racing).apply {
                environment()["XDG_CONFIG_HOME"] = home.absolutePath
            }.start()
            val response = process.inputStream.bufferedReader().readText().trim()
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.waitFor())
            assertEquals("sent", response)
            assertFalse(target.resolveSibling("replacement").exists())
            assertEquals(swap, "reviewed", out.readText())
        }
    }

    @Test
    fun onlyExplicitPreflightRefusalsAllowRollback() = runTest {
        suspend fun start(response: String?) = SshManagedApps { response }.start(app, "b".repeat(64), launch, null)
        assertEquals(StartResult.REFUSED, start("unsupported"))
        assertEquals(StartResult.REFUSED, start("refused"))
        assertEquals(StartResult.SENT, start("sent"))
        for (response in listOf(null, "", "unknown", "sent\nrefused")) {
            assertEquals(StartResult.UNKNOWN, start(response))
        }
    }

    @Test
    fun untrustedTextAndInvalidArgumentsCannotEnterExec() {
        val command = managedCommand(app, "b".repeat(64), start = launch)
        assertFalse("unsafe" in command)
        assertFalse("opaque" in command)
        assertFalse("kill " in command)
        for (bad in listOf(app.copy(port = 0), app.copy(port = 65536), app.copy(interactive = true), app.copy(scriptDigest = "bad;true"))) {
            assertThrows(IllegalArgumentException::class.java) { managedCommand(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { managedCommand(app, ";true", start = launch) }
    }

    @Test
    fun missingOrDriftedHelperAndMissingScriptCannotExecute() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        val home = files.newFolder("user home")
        val base = home.resolve("NVIDIA/Sync")
        fun checkProbe() {
            val process = ProcessBuilder("sh", "-c", managedCommand(app, "b".repeat(64), start = launch)).apply {
                environment()["XDG_CONFIG_HOME"] = home.absolutePath
            }.start()
            val response = process.inputStream.bufferedReader().readText().trim()
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.waitFor())
            assertEquals("unsupported", response)
        }
        checkProbe()
        val helper = base.resolve("bin/nvsync-managed-port.sh")
        helper.parentFile!!.mkdirs()
        helper.writeText("exit 42")
        checkProbe()
        base.resolve("bin/scripts/port-39232.bash").apply {
            parentFile!!.mkdirs()
            writeText("exit 42")
        }
        checkProbe()
    }

    @Test
    fun readOnlyProbeRefusesStaleRecordAndUnrelatedListener() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        val home = files.newFolder("test")
        val base = home.resolve("NVIDIA/Sync")
        val fixture = "inert fixture".encodeToByteArray()
        // Exercise the local read-only checks with inert data. No helper invocation.
        val socket = ServerSocket(0, 1, InetAddress.getByName(APP_LOOPBACK))
        val entry = app.copy(port = socket.localPort, scriptDigest = fixture.sha256())
        val command = managedCommand(entry).replace(SYNC_HELPER_0162, fixture.sha256())
        fun inspect(): String {
            val process = ProcessBuilder("sh", "-c", command).apply {
                environment()["XDG_CONFIG_HOME"] = home.absolutePath
            }.start()
            val result = process.inputStream.bufferedReader().readText().trim()
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.waitFor())
            return result
        }
        socket.use {
            base.resolve("bin/nvsync-managed-port.sh").apply {
                parentFile!!.mkdirs()
                writeBytes(fixture)
            }
            base.resolve("logs/scripts").mkdirs()
            assertEquals("unsupported", inspect())
            base.resolve("bin/scripts/port-${entry.port}.bash").apply {
                parentFile!!.mkdirs()
                writeBytes(fixture)
            }
            assertEquals("unknown", inspect())
        }
        assertEquals("stopped", inspect())
        base.resolve("session/ports/port-${entry.port}.pgid").apply {
            parentFile!!.mkdirs()
            writeText("99999999\n")
        }
        assertEquals("unknown", inspect())
    }

    @Test
    fun emptyOutputAndWrongUuidNeverProveSuccess() = runTest {
        for (response in listOf(null, "", "unknown", "123", "exit ${UUID.randomUUID()} 0", "exit $launch 256", "running $launch 1 2 3 1")) {
            assertEquals(AppProcess.Uncertain, SshManagedApps { response }.inspect(app, launch))
        }
        val running = SshManagedApps { "running $launch 42 123 456 0" }
        assertNull((running.inspect(app, null) as AppProcess.Running).claim)
        assertEquals(AppProcess.Running(Claim(launch, 42, 123, 456), false), running.inspect(app, launch))
        assertEquals(AppProcess.Exited(0), SshManagedApps { "exit $launch 0" }.inspect(app, launch))
    }
}
