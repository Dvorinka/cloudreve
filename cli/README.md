# Cloudreve CLI

A command-line client for Cloudreve. File operations, transfers, shares, and account management with **`cloudreve-cli`** or **`cr`**.

**Linux · macOS · Windows** · Standalone binaries · Text and JSON output

> [!IMPORTANT]
> Under active development. Features and interfaces may change. Stay tuned for updates.

[Command reference](docs/usage.md) · [Contributing](docs/development.md) · [Releases](https://github.com/Dvorinka/cloudreve/releases) · [MIT](LICENSE)

## Install

Linux and macOS:

```sh
curl -fsSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/cli/install.sh | sh
```

Windows (PowerShell):

```powershell
irm https://raw.githubusercontent.com/Dvorinka/cloudreve/master/cli/install.ps1 | iex
```

The installer picks the newest `cli-v*` release, verifies its SHA-256 checksum, and installs `cloudreve-cli` and `cr` on your PATH. Pin a version with `--version X.Y.Z` (`$env:CLOUDREVE_CLI_VERSION` on Windows); `install.sh --help` or the `install.ps1` header lists `--dir`, `--force`, and `--uninstall`.

[Download an archive](https://github.com/Dvorinka/cloudreve/releases) manually if you prefer. Each release includes both executable names and SHA-256 checksums. No separate Node.js or Bun installation is required.

## Usage

```sh
cr auth login --server https://cloud.example --email you@example.com
cr ls /my/
cr mkdir /my/Documents
cr cp local:./report.pdf /my/Documents/
cr cp local:./assets /my/assets --recursive --overwrite
cr cp /my/Documents/report.pdf local:./downloaded.pdf
cr view /my/Documents --layout gallery --order size --order-direction desc
cr sync status
cr sync reconcile
cr conflict show notes.docx
cr conflict keep-local notes.docx
cr conflict save-as-new notes.docx
```

Passwords are prompted securely. Remote paths start at `/my/`; local paths use `local:`.

## Output

Example listing:

```text
$ cr ls /my/
Modified times: UTC
TYPE        SIZE  MODIFIED          NAME
dir            —  2026-09-20 09:41  Documents/
file     2.3 MiB  2026-09-20 09:42  report.pdf
file     1.5 KiB  2026-09-20 09:43  notes.md
```

`--json` returns structured output. `--no-prompt` disables interactive prompts.

### Browser login · development builds

```sh
cr auth login --server https://cloud.example
```

The browser returns directly to a temporary local callback. No code copying is required. Browser and CLI run on the same computer; `--no-open` prints the URL instead. This requires a server with the built-in Cloudreve CLI OAuth application enabled and is not included in CLI 1.0.0.

Password login supports OTP and supplied CAPTCHA answers through `--secrets-stdin`. Interactive CAPTCHA is handled in the browser.

## Compatibility

Cloudreve **≥4.17.0 and <5**. `trash empty` requires 4.18.0 or later.

## Development

```sh
mise install
mise run setup
mise run check
mise run release:build
```

---

[Cloudreve](https://github.com/cloudreve/cloudreve) · [Foundation](https://github.com/cloudreve/foundation) · [SDK](https://github.com/cloudreve/sdk) · **CLI**
