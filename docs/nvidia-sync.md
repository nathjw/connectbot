# NVIDIA Sync Custom Apps compatibility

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

The live SSH sheet reads the catalogue without launching anything. Interactive
entries show details. For other entries, `autoOpen` selects browser mode. A port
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
The test supplies a synthetic catalogue to the sheet and uses real sshlib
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
