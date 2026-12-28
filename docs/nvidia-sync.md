# NVIDIA Sync Custom Apps compatibility

## Opening a host

When you visit an interactive SSH session, ConnectBot checks the authenticated
destination for visible NVIDIA Sync apps. The first screen is **Custom Apps**
when it finds any. A missing, empty, hidden, unreadable or unsupported catalogue
takes you to the terminal. You can also tap **Terminal** while discovery is in
progress. A late response won’t switch you back.

<img src="images/custom-apps.png" width="270" alt="Custom Apps list with a Terminal shortcut and a per-host switch"> <img src="images/app-tunnel.png" width="270" alt="Connected app showing the local address, copy and close tunnel controls">

These Android screens use a sample catalogue and simulated service states.

- Tap **Open** for a web service or **Connect** to get a local address. **Review**
  asks you to confirm an unverified destination. Tap the app name for details.
- Tap the grid in the terminal toolbar or choose **Custom Apps** in the menu.
  Refresh the list after making changes in desktop Sync.
- Turn off **Open apps first on this host** below the list to skip automatic
  discovery next time. This device stores the choice per saved host, username,
  hostname and SSH port. Temporary sessions use the default.

Discovery uses a read-only SSH exec channel and only runs when you visit the
session. The result stays with that live connection. Discovery never runs an
app, creates a tunnel or opens the browser. Mosh, forwarding-only connections,
local sessions and Telnet skip discovery.

## Catalogue

On a Linux account with NVIDIA Sync 0.162.0-9, the observed file was
`~/.config/NVIDIA/Sync/config/custom.json`. The [NVIDIA Applications guide](https://docs.nvidia.com/sync/latest/applications.html)
specifies `$XDG_CONFIG_HOME/NVIDIA/Sync` when the remote account sets that variable.
Resolve the directory in the connected account. Refresh the file after desktop edits.

The [sanitized fixture](../app/src/test/resources/sync/custom-0.162.0-9.json) preserves
the single observed record's shape and flags. Only its ID, name, port and URL changed.
The account had an empty `scriptContent`, no per-port script directory and no installed
remote helper. Discovery can still work. There is no evidence that this entry can be started.

`SyncCustomAppsReader` expects a UTF-8 JSON array. It treats IDs as opaque strings,
requires unique IDs and unique decimal string ports in 1–65535, and preserves
`shown`, `autoOpen` and `interactive` independently. Hidden entries remain in the model.
The full HTTP localhost URL supplies the path for a phone tunnel. A missing or
empty URL defaults to root. Different authorities, ports, query strings, fragments
and ambiguous paths are rejected. Script bodies and extra fields are discarded.

Cap the incoming stream at 1 MiB before buffering. Reject invalid or ambiguous
catalogues as a whole so a duplicate never leaves one entry actionable. An object
envelope is unsupported. A valid empty array means there are no apps. Limits, optional
URL handling and strict validation are reader policies. Web and interactive cases in
the tests are synthetic variations on the observed entry.

## Connecting to an existing service

Interactive entries show details. For other entries, `autoOpen` selects browser mode. A port
number or root path alone says nothing about the protocol. No connection is
attempted until the user chooses an action.

The optional Linux ownership check reads metadata only. On the observed Sync
version the wrapper holds a write lock on file descriptor 9 for the life of its
process group. ConnectBot checks for the helper and per-port script, matches
that descriptor to the claim, then checks for a single IPv4 listener on the
loopback or wildcard address with a socket inode held by a group member.
It repeats the check on Open or Connect. This is evidence of a managed
listener at the time of inspection. It cannot authenticate the service or
guarantee the listener will remain unchanged. Missing files, denied access,
different helper conventions and inconclusive results all lead to Review.
Confirm the SSH account, host and destination port before proceeding.

The phone binds `127.0.0.1` to the destination host’s `127.0.0.1`. If the
preferred port is unavailable, choose whether to let the OS assign another.
Remote TCP confirmation uses an SSH direct channel. Browser mode checks the
actual local forwarding path with HTTP HEAD, without following redirects or
sending credentials. Authentication challenges and a rejected HEAD method can
still be opened in the browser. Only the browser can complete sign-in. Other
apps on the phone can also access the local port while the tunnel is open.
Close tunnel releases the phone listener. Disconnect closes all tunnels owned
by that SSH session. Neither action sends a command to a remote app.

## Emulator integration test

`AppTunnelDeviceTest` runs only with the `fixtureHostKey` instrumentation
argument. Use a disposable emulator and isolated test servers. The fixture
listens on the development machine’s loopback interface, reachable at
`10.0.2.2` in the emulator. Use three SSH listeners with a shared ephemeral
host key and the test account `tester` with password `fixture`. Permit only
direct TCP forwarding to loopback ports 39101 and 39102 on SSH listeners
39111 and 39112. Deny all forwarding on 39113. No SSH shell or exec support
is needed. Serve HTTP HEAD and GET for `/nested/a%20b/` on port 39101.
Leave 39102 closed. Pass the base64 SSH public key blob as the pin.

With the OSS debug and test APKs installed, route the second SSH listener
through ADB so each host has a different address on the emulator.

```sh
adb reverse tcp:39112 tcp:39112
adb shell am instrument -w -e fixtureHostKey "$FIXTURE_PUBLIC_KEY" \
  -e class org.connectbot.transport.AppTunnelDeviceTest \
  org.nathjw.connectbot.tests/org.connectbot.HiltTestRunner
adb reverse --remove tcp:39112
```

Run again with `-e noBrowser true` on an emulator without an HTTP handler.
The test supplies a synthetic catalogue to the screen and uses real sshlib
clients and sockets for the forwarding checks.

## Process behavior on 0.162.0-9

The installed desktop package contains a Bash helper intended for remote deployment
at `bin/nvsync-managed-port.sh`. Its interfaces below were checked against that
version. Treat them as version-specific. Never install or modify the helper on discovery.

| Operation | Arguments in order | Evidence |
|---|---|---|
| `start-background` | script, record, stdout, stderr, optional launch UUID | Returns after publishing a claim. A duplicate launch against a live claim failed. |
| `observe` | record, stderr, launch UUID | Returns a completion report for the matching launch. Running and wrong UUID both returned empty output. |
| `stop` | claimed process group ID, record | A mismatch failed and left the original job alive. A matched stop released the claim after exit. |
| `start-terminal` | script, record | Requires a separate interactive PTY. Interface inspected only. |

Use the account home as the working directory. The script is `bin/scripts/port-<port>.bash`,
the claim is `session/ports/port-<port>.pgid`, and logs are `logs/scripts/port-<port>.out`
and `.err`. The helper uses a file lock and process group. A script exiting with code 7
left a record, and its observation included the exit code and stderr. Treat that output
as sensitive. No general status command was found. Never use a record alone to signal
a process or assume that another client's launch UUID is available.

These checks used disposable jobs, private scratch files and the packaged helper,
without running a user app. A test without timely reaping of child processes made
stop report a failure and preserve the claim. With normal reaping, stop succeeded.
Surface uncertain outcomes and reconcile them before retrying. Live SSH, desktop
refresh, cross-client stop and PTY behavior still need an integration test.

## Phone process controls and verification status

**No desktop version is enabled for remote process control.** Discovery and
temporary forwarding remain available. In a fresh isolated Linux account,
the 0.162.0-9 desktop CLI reported a running Sync connection with no ports.
An independent OpenSSH exec confirmed the account home was its working
directory. The catalogue, per-port script and helper were all absent. The
read-only phone probe returned `unsupported`. This verifies the missing-helper
case only. No app was provisioned in that account. The desktop-to-phone
launch, observation, detach, reattach, stop and desktop relaunch sequence
remains unverified. Treat all other versions as unsupported too.

The implementation under test uses the following restrictions.

* Only an independently verified release can enter `verifiedSyncHelpers`.
  The packaged 0.162.0-9 helper has SHA-256
  `513f4d24beac0d3004db24c1d6fd5aacfa70bc190e27cd5c41dc62ee8d3d778f`.
  Its presence alone cannot qualify a release. The candidate probe requires
  Linux, Python 3 in isolated mode, Bash, a readable procfs, advisory locks
  and private account-owned files. Missing tools or evidence fail closed.
  The host must also support Python’s `os.memfd_create` and Linux file seals.
  The probe holds the verified helper and script bytes in sealed anonymous
  files. The wrapper inherits those descriptors and opens them through
  `/proc/self/fd`. A concurrent desktop replacement cannot substitute new
  bytes. The probe verifies the wrapper’s descriptors, seals and digests
  again when checking a phone claim. Confirm descriptor inheritance and
  script compatibility during qualification, since the script sees a
  descriptor path in `$0` and `BASH_SOURCE`.
* The reader retains a digest of nonblank script content for comparison to
  the deployed bytes. A second digest binds an operation to the exact
  catalogue read just before it. The SSH operation uses the authenticated
  account home and a fresh exec channel. No PTY, installer, script upload,
  saved forward or agent forwarding is involved.
* A running wrapper must match the group leader, account, command arguments,
  launch ID, record inode and lock on descriptor 9. The listener and the
  tunnel are checked separately. Only this SSH session’s own launch can be
  stopped. The confirmation binds the launch ID, group, birth time and inode.
  The helper and a subsequent inspection must both confirm shutdown before
  the phone releases the corresponding tunnel.
* Check again probes one app even if the discovery budget expired early.
  A pre-launch refusal restores the prior attempt. A lost reply preserves
  the new UUID. A readiness timeout leaves a verified claim available for
  a fresh stop check. After an acknowledged stop, refresh or Check again
  can finish verification and release the tunnel without resending Stop.
  An unlocked stale record,
  missing acknowledgement or empty observation cannot report success.
  Completion requires a matching UUID and a valid exit code. The helper’s
  diagnostic tail stays on the host. Closing a tunnel or leaving the terminal
  never sends a stop request.

### Qualification on a disposable account

Use an authorized disposable installation with apps created in desktop Sync.
Record the desktop version and deployed helper and script digests. Verify
the account home, path layout, file ownership, lock, wrapper arguments,
process group and listener via separate SSH execs. Use benign jobs with
known exits and a disposable HTTP service. Do not collect logs or raw
observation output.

1. Launch a stopped web app from the phone. Confirm one launch ID and one
   browser handoff through the loopback tunnel. Check desktop visibility.
2. Close the phone tunnel, verify the same host process persists and open
   it again. Cancel Stop once. Then confirm Stop and verify the group,
   claim, listener and only that phone tunnel are gone. Relaunch on desktop.
3. Check duplicate launches from both clients, unrelated listeners, a stale
   record, a desktop edit, a lost reply and a reconnect during startup.
   Confirm that a desktop-owned launch cannot be stopped from the phone.
4. Check a service that starts after 30 seconds, successful and failed short
   jobs with no listener, a wrong UUID, a refused stop and a missing or
   changed helper. Verify no background browser opens on leaving the session.

The local tests exercise these state transitions with controlled responses.
The Compose screenshots use simulated process evidence. Neither is evidence
of a working desktop deployment.
