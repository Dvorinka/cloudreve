# Usage

`cloudreve-cli` and `cr` are equivalent. Help is available with `cr --help`, `cr help COMMAND`,
and `cr GROUP --help`.

## Files

Remote paths use `/my/`, `/trash/`, `/shared_with_me/`, or `/share/ID/`. Relative remote paths
resolve against `--cwd`, which defaults to `/my/`. Local operands always use `local:`.

```sh
cr ls /my/
cr stat /my/report.pdf
cr mkdir /my/Documents
cr cp local:./report.pdf /my/Documents/
cr cp local:./photos /my/Photos --recursive
cr cp /my/Documents/report.pdf local:./report.pdf
cr mv /my/report.pdf /my/renamed.pdf
cr cat /my/notes.txt
cr rm /my/renamed.pdf
```

`ls` follows each folder's synced view preferences unless `--order-by` or
`--order-direction` overrides them. The effective layout and sort can be inspected or changed:

```sh
cr view /my/Documents
cr view /my/Documents --layout gallery --order size --order-direction desc
cr view /my/Documents --no-thumbnail --gallery-width 220
cr view /my/Documents --reset
```

`--reset` removes the folder override so it inherits from its parent again. Partial updates
preserve the columns and other preferences configured in the web app or Android app.
View writes require a personal folder and a server with view sync enabled.

`rm` moves entries to trash. Permanent deletion requires `--permanent --yes`, plus
`--recursive` for directories. Overwriting downloads or uploads requires `--overwrite`.
`touch` creates an absent empty file; it does not change existing timestamps. Downloads
finalize atomically. Interrupted transfers can be inspected with `cr transfer list` and
continued with `cr transfer resume ID`.

Recursive upload (`--recursive`) creates missing folders parent-first. With `--overwrite`
it merges into an existing remote directory tree instead of rejecting the destination:
existing directories are reused and existing files are replaced using their current entity
as the version precondition, so a concurrent remote edit fails with a version conflict instead
of silently winning. Files and folders that collide with the wrong type are rejected.

`write` always saves with the entity read at the start of the command, so a concurrent remote
change is reported as a version conflict; pass `--create` to create a missing file before saving.
`version promote` and `version delete` report lock conflicts in structured errors; pass
`--show-lock-tokens` only when you explicitly need the bearer lock handle. `--json` errors
include `locks` when the server rejects a write due to an active lock.

## Desktop sync status and conflicts

The desktop sync client keeps its inventory in `~/.cloudreve/meta.db` (override with
`--sync-db` or `CLOUDREVE_SYNC_DB`). These commands work offline without a profile, and read
`drives.json` next to the database unless `--sync-drives` or `CLOUDREVE_SYNC_DRIVES` overrides it.

```sh
cr sync status
cr sync status --json
cr sync status --fail-on-issues
cr sync tasks --status failed
cr sync reconcile
cr sync retry --all-failed
cr sync retry failed-task-id
cr conflict list
cr conflict list --state pending --json
cr conflict show 42
cr conflict resolve 42 --keep-local
cr conflict resolve notes.docx --keep-remote
cr conflict resolve notes.docx --save-as-new
cr conflict keep-local /path/to/synced/notes.docx
cr conflict keep-remote 42
cr conflict save-as-new 42
```

`sync status` reports pending conflicts, active/failed/cancelled tasks, and local snapshot
drift (locally modified or missing tracked files). `--fail-on-issues` exits 1 when any issue
is present and puts the full summary in the JSON error's `outcomes` field. `sync reconcile`
queues uploads for locally modified drifted files while leaving pending conflicts and missing
local files alone. `sync retry` requeues failed tasks (`--all-failed`), cancelled tasks
(`--all-cancelled`), or explicit IDs; it skips tasks whose path already has an active task.

Conflict targets can be the numeric conflict id, the full local path, or a unique path suffix.
`conflict show` includes local size/mtime, remote size/update time, and any preserved
`__conflict__` copies next to the file. `keep-local` marks the inventory state as `override` and
queues an upload task that forces the local bytes over the remote version. `keep-remote` marks
the conflict `keep_remote` and cancels queued uploads; the desktop sync planner then deletes the
local copy through its watcher event blocker and restores the remote version on its next pass
(within a few seconds while the desktop app is running, or on startup). `save-as-new` marks the
conflict `save_as_new`; the planner moves the local copy aside to a visible conflict path and
restores the remote version at the original path. Resolving an unknown target exits 1; invalid
flag combinations exit 2.

## Accounts

```sh
cr auth login --name personal --server https://cloud.example --email you@example.com
cr auth login --name work --server https://team.example --email you@company.example
cr auth status
cr auth switch personal
cr ls /my/ --profile work
cr auth logout work
```

A login saves and selects its named account. `--profile` selects only the current invocation;
otherwise `CLOUDREVE_PROFILE`, then the saved selection applies. Logging out never silently
switches to another account. Config lives under `~/.config/cloudreve` unless overridden by
`CLOUDREVE_CONFIG_DIR` or `--config-dir`.

macOS uses Keychain by default. Other platforms use the native credential store. Headless
hosts without a usable native store can explicitly choose `--credential-store file` during
login. File storage is plaintext with restrictive filesystem permissions; protect the config
directory and transfer checkpoints. There is no automatic plaintext fallback.

Passwords and other secrets are never ordinary command arguments. Login also accepts
`--password-stdin`, `--credential-stdin`, or `--secrets-stdin` for explicit piped input.

## Browser sign-in

```sh
cr auth login --server https://cloud.example
cr auth login --server https://cloud.example --no-open
```

Browser OAuth is the default. A temporary listener binds to a random port on `127.0.0.1`.
The browser returns an authorization code and state to that listener; tokens are exchanged
through the CLI's connection to the server. The listener closes after success, denial,
cancellation, or timeout. Incomplete login never saves credentials.

`--no-open` prints the authorization URL for a browser on the same computer. `--timeout`
sets the callback deadline in milliseconds. The default built-in login deadline is ten minutes.

The server must have the built-in Cloudreve CLI OAuth application enabled and support loopback
redirect ports. Generic OAuth exists from Cloudreve 4.12.0; the CLI otherwise requires 4.17.0
or later. Built-in application availability is checked directly. Custom registered loopback
clients remain supported through `--authorize-url` and a client secret in `--secrets-stdin`.

Password sign-in supports email/password and OTP. CAPTCHA cannot be solved interactively in
the terminal; it needs a supplied answer (and ticket when required) via `--secrets-stdin`, or
browser sign-in.

## Automation

```sh
cr ls /my/ --json
cr cat /my/notes.txt > notes.txt
cr watch /my/ --json
```

Data goes to stdout; diagnostics and prompts go to stderr. `--json` produces versioned
`{ "schemaVersion": 1, "data": ... }` envelopes; `watch --json` uses NDJSON. JSON errors go to
stderr. `cat` streams bytes and rejects `--json`. Always check exit status before consuming
output: interrupted streams can be incomplete.

Listings traverse all pages unless explicitly limited with `--limit`. JSON includes
pagination metadata. `--no-prompt`, redirected streams, and JSON mode disable interactive
prompts. Color respects `NO_COLOR` and `TERM=dumb`. For slow links, set
`CLOUDREVE_REQUEST_TIMEOUT_MS` to override the 30-second authenticated request timeout.

| Exit status | Meaning                                |
| ----------- | -------------------------------------- |
| 0           | Success                                |
| 1           | Operation failure                      |
| 2           | Invalid input or confirmation required |
| 4           | Authentication required                |
| 130 / 143   | Interrupted by SIGINT / SIGTERM        |
