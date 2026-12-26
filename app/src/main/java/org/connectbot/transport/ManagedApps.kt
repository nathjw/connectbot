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

import org.connectbot.data.SyncCustomApp
import java.util.UUID

/** A claim is only actionable for a launch initiated on this authenticated session. */
internal data class Claim(val launch: UUID, val group: Int, val started: Long, val inode: Long)

internal sealed interface AppProcess {
    data object Stopped : AppProcess
    data class Running(val claim: Claim?, val listening: Boolean, val instance: UUID? = claim?.launch) : AppProcess
    data class Exited(val code: Int) : AppProcess
    data object Uncertain : AppProcess
    data object Unsupported : AppProcess
}

internal enum class StartResult { REFUSED, SENT, UNKNOWN }

internal interface ManagedApps {
    suspend fun inspect(app: SyncCustomApp, launch: UUID?): AppProcess

    // Neither a returned acknowledgement nor a lost one establishes the process state.
    suspend fun start(app: SyncCustomApp, revision: String, launch: UUID, previous: UUID?): StartResult

    suspend fun stop(app: SyncCustomApp, revision: String, claim: Claim): Boolean
}

// The package fingerprint alone is insufficient to qualify a deployment.
// Only add a production allowlist entry after the real SSH interoperability test.
internal const val SYNC_HELPER_0162 = "513f4d24beac0d3004db24c1d6fd5aacfa70bc190e27cd5c41dc62ee8d3d778f"
internal val verifiedSyncHelpers = emptySet<String>()

internal class SshManagedApps(
    private val execute: suspend (String) -> String?,
) : ManagedApps {
    override suspend fun inspect(app: SyncCustomApp, launch: UUID?): AppProcess {
        if (app.interactive || app.scriptDigest == null) return AppProcess.Unsupported
        val result = execute(managedCommand(app, previous = launch)) ?: return AppProcess.Uncertain
        return when (result) {
            "unsupported" -> AppProcess.Unsupported
            "stopped" -> AppProcess.Stopped
            else -> parseEvidence(result, launch)
        }
    }

    override suspend fun start(app: SyncCustomApp, revision: String, launch: UUID, previous: UUID?): StartResult = when (execute(managedCommand(app, revision, previous, launch))) {
        "refused", "unsupported" -> StartResult.REFUSED
        "sent" -> StartResult.SENT
        else -> StartResult.UNKNOWN
    }

    override suspend fun stop(app: SyncCustomApp, revision: String, claim: Claim): Boolean = execute(managedCommand(app, revision, claim.launch, stop = claim)) == "stopped"
}

private fun parseEvidence(line: String, launch: UUID?): AppProcess {
    val parts = line.split(' ')
    if (parts.size == 3 && parts[0] == "exit" && launch != null && parts[1] == launch.toString()) {
        val code = parts[2].toIntOrNull() ?: return AppProcess.Uncertain
        if (code in 0..255) return AppProcess.Exited(code)
    }
    if (parts.size != 6 || parts[0] != "running" || parts[5] !in setOf("0", "1")) return AppProcess.Uncertain
    val id = runCatching { UUID.fromString(parts[1]) }.getOrNull() ?: return AppProcess.Uncertain
    if (launch != null && launch != id) return AppProcess.Uncertain
    val group = parts[2].toIntOrNull() ?: return AppProcess.Uncertain
    val started = parts[3].toLongOrNull() ?: return AppProcess.Uncertain
    val inode = parts[4].toLongOrNull() ?: return AppProcess.Uncertain
    if (group <= 1 || started <= 0 || inode <= 0) return AppProcess.Uncertain
    return AppProcess.Running(launch?.let { Claim(it, group, started, inode) }, parts[5] == "1", id)
}

private val digest = Regex("[0-9a-f]{64}")

// One exec, no PTY. The remote probe compares fixed-format digests, never
// catalogue strings. Keep the final checks and helper invocation together.
internal fun managedCommand(
    app: SyncCustomApp,
    revision: String? = null,
    previous: UUID? = null,
    start: UUID? = null,
    stop: Claim? = null,
): String {
    require(!app.interactive && app.port in 1..65535 && app.scriptDigest?.matches(digest) == true)
    require(start == null || stop == null)
    require(stop == null || (stop.launch == previous && stop.group > 1 && stop.started > 0 && stop.inode > 0))
    require(if (start != null || stop != null) revision?.matches(digest) == true else revision == null)
    val args = listOf(app.port, app.scriptDigest, revision, previous, start, stop?.group, stop?.started, stop?.inode)
    return "python3 -I -c '$probe' " + args.joinToString(" ") { it?.toString() ?: "-" }
}

// Linux /proc and the wrapper contract are specific to the inspected package.
// A probe failure (including missing tools, access denial or a race) must never
// turn into a positive observation. Only fixed metadata may reach SSH stdout.
private val probe = """
    import fcntl, hashlib, os, pwd, re, stat, subprocess, sys
    from pathlib import Path

    port, script_hash, revision, previous, launch, group, started, inode = sys.argv[1:]
    def finish(message):
        print(message)
        sys.exit(0)

    def require(condition):
        if not condition:
            # All start preconditions precede invocation. A helper failure or
            # lost response instead propagates as a nonzero or missing reply.
            finish("refused" if launch != "-" else "unknown")

    home = Path.home()
    os.chdir(home)
    os.environ.pop("SSH_AUTH_SOCK", None)
    base = Path(os.getenv("XDG_CONFIG_HOME") or home / ".config") / "NVIDIA/Sync"
    helper = base / "bin/nvsync-managed-port.sh"
    script = base / ("bin/scripts/port-" + port + ".bash")
    record = base / ("session/ports/port-" + port + ".pgid")
    out = base / ("logs/scripts/port-" + port + ".out")
    err = out.with_suffix(".err")
    diag = Path(str(record) + ".diagnostics")
    config = base / "config/custom.json"
    uid = os.getuid()
    require(home.is_absolute() and base.is_absolute() and os.stat(".").st_uid == uid)
    require(home.samefile(Path("/proc/self/cwd")) and home.samefile(pwd.getpwuid(uid).pw_dir))
    require(Path("/proc/self").is_dir() and os.uname().sysname == "Linux")
    def safe(path, directory=False):
        try:
            info = path.lstat()
        except FileNotFoundError:
            return False
        require(info.st_uid == uid and info.st_mode & 0o022 == 0)
        if directory:
            require(stat.S_ISDIR(info.st_mode))
        else:
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1)
        return True

    def verified(path, expected):
        if not safe(path):
            finish("unsupported")
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
            data = stream.read(1048577)
        if not 0 < len(data) <= 1048576 or hashlib.sha256(data).hexdigest() != expected:
            finish("unsupported")
        return data

    # The supervisor and wrapper reopen both arguments. Inherit sealed
    # snapshots above the descriptors reserved for the lease and reporting.
    # No deployment file is created, locked against editing, or rewritten.
    seals = fcntl.F_SEAL_SEAL | fcntl.F_SEAL_WRITE | fcntl.F_SEAL_SHRINK | fcntl.F_SEAL_GROW
    def snapshot(data):
        temp = os.memfd_create("sync", os.MFD_ALLOW_SEALING | os.MFD_CLOEXEC)
        try:
            require(os.write(temp, data) == len(data))
            fcntl.fcntl(temp, fcntl.F_ADD_SEALS, seals)
            os.lseek(temp, 0, os.SEEK_SET)
            return fcntl.fcntl(temp, fcntl.F_DUPFD_CLOEXEC, 32)
        finally:
            os.close(temp)

    def pinned_argument(proc, argument, expected):
        match = re.fullmatch(rb"/proc/self/fd/([0-9]{1,9})", argument)
        require(match and int(match[1]) >= 32)
        with (proc / "fd" / match[1].decode()).open("rb") as stream:
            require(fcntl.fcntl(stream, fcntl.F_GET_SEALS) & seals == seals)
            require(hashlib.sha256(stream.read(1048577)).hexdigest() == expected)

    for path in (base, helper.parent, script.parent, config.parent, base / "session", record.parent, base / "logs", out.parent, diag):
        safe(path, True)
    helper_fd = snapshot(verified(helper, "$SYNC_HELPER_0162"))
    script_fd = snapshot(verified(script, script_hash))
    pinned_helper = "/proc/self/fd/%d" % helper_fd
    pinned_script = "/proc/self/fd/%d" % script_fd
    require(out.parent.is_dir() and os.access(out.parent, os.W_OK))
    for path in (out, err, diag / "launch", diag / "exit", diag / "launch.tmp", diag / "exit.tmp"):
        safe(path)

    def invoke(*args):
        return subprocess.run(["bash", pinned_helper, *args], pass_fds=(helper_fd, script_fd), stdin=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, stdout=subprocess.PIPE, timeout=6, check=True).stdout

    def listeners():
        result = []
        for table in ("tcp", "tcp6"):
            with open("/proc/net/" + table) as lines:
                require("local_address" in next(lines))
                for line in lines:
                    fields = line.split()
                    address, number = fields[1].split(":")
                    if fields[3] == "0A" and int(number, 16) == int(port):
                        require(address in ("0100007F", "00000000") and int(fields[7]) == uid)
                        result.append(fields[9])
        require(len(result) <= 1)
        return result

    def members(pgid):
        for entry in Path("/proc").iterdir():
            if entry.name.isdecimal():
                try:
                    if os.getpgid(int(entry.name)) == pgid:
                        yield entry
                except ProcessLookupError:
                    pass

    def owns(pgid, socket):
        for member in members(pgid):
            for fd in (member / "fd").iterdir():
                try:
                    if os.readlink(fd) == "socket:[" + socket + "]":
                        return True
                except FileNotFoundError:
                    pass
        return False

    def inspect():
        sockets = listeners()
        if not safe(record):
            require(not sockets)
            return "stopped"
        with record.open("rb") as lease:
            raw = lease.read(32)
            require(re.fullmatch(rb"[1-9][0-9]{0,8}\n", raw))
            pid = int(raw)
            require(pid > 1)
            try:
                fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                pass
            else:
                require(previous != "-" and not sockets and not any(members(pid)))
                result = invoke("observe", record, err, previous).split(b"\n", 4)
                require(len(result) == 5 and result[0] == b"nvsync-exit-v1" and result[1] == previous.encode())
                require(re.fullmatch(rb"[0-9]{1,3}", result[2]) and int(result[2]) <= 255)
                return "exit " + previous + " " + result[2].decode()
            proc = Path("/proc") / str(pid)
            require(os.getpgid(pid) == pid and proc.stat().st_uid == uid)
            require(os.path.samefile(lease.fileno(), proc / "fd/9"))
            require(re.search(r"^lock:.*FLOCK +ADVISORY +WRITE ", (proc / "fdinfo/9").read_text(), re.M))
            with (diag / "launch").open("rb") as proof:
                token = proof.read(64).decode().rstrip("\n")
            require(re.fullmatch(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", token))
            require(previous in ("-", token))
            argv = (proc / "cmdline").read_bytes().split(b"\0")
            require(len(argv) == 9 and argv[0] == b"bash" and argv[2] == b"__wrapper")
            require(argv[4:] == [os.fsencode(a) for a in (record, "background", token, err, "")])
            if previous == "-" and argv[1] == os.fsencode(helper):
                # A desktop wrapper is never granted phone stop authority.
                require(argv[3] == os.fsencode(script))
            else:
                pinned_argument(proc, argv[1], "$SYNC_HELPER_0162")
                pinned_argument(proc, argv[3], script_hash)
            birth = (proc / "stat").read_text().rsplit(")", 1)[1].split()[19]
            require(not sockets or owns(pid, sockets[0]))
            require(os.path.samefile(lease.fileno(), record) and os.path.samefile(record, proc / "fd/9"))
            return "running %s %s %s %s %d" % (token, pid, birth, record.stat().st_ino, bool(sockets))

    state = inspect()
    if revision == "-":
        finish(state)
    verified(config, revision)
    verified(helper, "$SYNC_HELPER_0162")
    verified(script, script_hash)
    if launch != "-":
        require(state == "stopped" or state.startswith("exit "))
        require(not listeners())
        invoke("start-background", pinned_script, record, out, err, launch)
        finish("sent")
    require(state.split()[:5] == ["running", previous, group, started, inode])
    invoke("stop", group, record)
    require(not any(members(int(group))) and not safe(record) and not listeners())
    finish("stopped")
""".trimIndent()
