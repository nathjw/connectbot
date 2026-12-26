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
The full HTTP localhost URL becomes a path for a future local tunnel. A missing or
empty URL defaults to root. Different authorities, ports, query strings, fragments
and ambiguous paths are rejected. Script bodies and extra fields are discarded.

Cap the incoming stream at 1 MiB before buffering. Reject invalid or ambiguous
catalogues as a whole so a duplicate never leaves one entry actionable. An object
envelope is unsupported. A valid empty array means there are no apps. Limits, optional
URL handling and strict validation are reader policies. Web and interactive cases in
the tests are synthetic variations on the observed entry.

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
