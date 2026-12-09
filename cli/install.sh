#!/bin/sh
# Install the Cloudreve CLI (`cloudreve-cli` and `cr`) from a GitHub release.
#
#   curl -fsSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/cli/install.sh | sh
#   curl -fsSL .../install.sh | sh -s -- --version 1.0.0 --dir ~/bin
#
# Options (or the matching environment variables):
#   --version X.Y.Z   CLOUDREVE_CLI_VERSION      release to install (default: newest cli-v*)
#   --dir DIR         CLOUDREVE_CLI_INSTALL_DIR  target directory (default: ~/.local/bin)
#   --force                                      replace a `cr` that is not ours
#   --uninstall                                  remove the binaries (config is kept)
#   CLOUDREVE_CLI_BASE_URL                       alternate release mirror (testing)
#
# The archive is verified against its published SHA-256 before anything is installed.
set -eu

REPO="Dvorinka/cloudreve"
BASE_URL="${CLOUDREVE_CLI_BASE_URL:-https://github.com/$REPO/releases/download}"
API_URL="https://api.github.com/repos/$REPO/releases"

version="${CLOUDREVE_CLI_VERSION:-}"
dir="${CLOUDREVE_CLI_INSTALL_DIR:-}"
force=0
uninstall=0
tmp=""

say() { printf '%s\n' "$*"; }
warn() { printf 'warning: %s\n' "$*" >&2; }
die() {
  printf 'error: %s\n' "$*" >&2
  exit 1
}
have() { command -v "$1" >/dev/null 2>&1; }

cleanup() {
  [ -n "$tmp" ] && rm -rf "$tmp"
  [ -n "$dir" ] && rm -f "$dir"/.cloudreve-cli.new.* "$dir"/.cr.new.* 2>/dev/null
  return 0
}

fetch() {
  if have curl; then
    curl -fsSL --proto '=https,file' --proto-redir '=https' --tlsv1.2 --retry 3 -o "$2" "$1"
  elif have wget; then
    wget -q --https-only -O "$2" "$1"
  else
    die "curl or wget is required"
  fi
}

sha256_of() {
  if have sha256sum; then
    sha256sum "$1" | cut -d ' ' -f 1
  elif have shasum; then
    shasum -a 256 "$1" | cut -d ' ' -f 1
  elif have openssl; then
    openssl dgst -sha256 "$1" | sed 's/^.*= //'
  else
    die "sha256sum, shasum or openssl is required to verify the download"
  fi
}

valid_version() {
  case "$1" in
  "" | *[!0-9.]* | .* | *. | *..*) return 1 ;;
  esac
  [ "$(printf '%s' "$1" | tr -cd '.' | wc -c | tr -d ' ')" = 2 ]
}

# Newest stable cli-v* release. The repo also publishes server/desktop/android
# releases, so /releases/latest cannot be used; scan a few pages instead.
latest_version() {
  page=1
  while [ "$page" -le 5 ]; do
    fetch "$API_URL?per_page=100&page=$page" "$tmp/releases.json" ||
      die "could not list releases (is $REPO reachable? pass --version to skip the lookup)"
    found=$(sed -n 's/.*"tag_name"[[:space:]]*:[[:space:]]*"cli-v\([0-9][0-9.]*\)".*/\1/p' \
      "$tmp/releases.json" | head -n 1)
    if [ -n "$found" ]; then
      printf '%s' "$found"
      return 0
    fi
    grep -q '"tag_name"' "$tmp/releases.json" || break
    page=$((page + 1))
  done
  die "no cli-v* release found for $REPO"
}

# True when $1 is a copy of the file $2 (a previous install of ours).
same_file() {
  [ -f "$1" ] && [ -f "$2" ] && cmp -s "$1" "$2"
}

place() { # source destination
  staged="$(dirname "$2")/.$(basename "$2").new.$$"
  cp "$1" "$staged"
  chmod 755 "$staged"
  mv -f "$staged" "$2"
}

usage() {
  cat <<'EOF_USAGE'
Usage: install.sh [--version X.Y.Z] [--dir DIR] [--force] [--uninstall]

  --version X.Y.Z   release to install (env CLOUDREVE_CLI_VERSION; default: newest cli-v*)
  --dir DIR         target directory (env CLOUDREVE_CLI_INSTALL_DIR; default: ~/.local/bin)
  --force           replace a `cr` that is not the Cloudreve CLI
  --uninstall       remove the binaries (accounts and credentials are kept)
EOF_USAGE
}

parse_args() {
  while [ $# -gt 0 ]; do
    case "$1" in
    --version)
      [ $# -ge 2 ] || die "--version needs a value"
      version="${2#cli-v}"
      shift 2
      ;;
    --dir)
      [ $# -ge 2 ] || die "--dir needs a value"
      dir="$2"
      shift 2
      ;;
    --force)
      force=1
      shift
      ;;
    --uninstall)
      uninstall=1
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *) die "unknown option: $1 (try --help)" ;;
    esac
  done
}

do_uninstall() {
  removed=0
  if [ -e "$dir/cloudreve-cli" ] || [ -L "$dir/cloudreve-cli" ]; then
    # Remove `cr` first, while `cloudreve-cli` is still there to compare against.
    if same_file "$dir/cr" "$dir/cloudreve-cli"; then
      rm -f "$dir/cr"
    fi
    rm -f "$dir/cloudreve-cli"
    removed=1
  fi
  if [ "$removed" = 1 ]; then
    say "Removed cloudreve-cli from $dir"
    say "Accounts and credentials in ~/.config/cloudreve were left in place."
  else
    say "Nothing to remove in $dir"
  fi
}

main() {
  parse_args "$@"

  [ -n "${HOME:-}" ] || die "HOME is not set"
  [ -n "$dir" ] || dir="$HOME/.local/bin"

  if [ "$uninstall" = 1 ]; then
    do_uninstall
    return 0
  fi

  os=$(uname -s)
  arch=$(uname -m)
  case "$os" in
  Linux) os=linux ;;
  Darwin) os=macos ;;
  *) die "unsupported OS '$os' (on Windows use install.ps1)" ;;
  esac
  case "$arch" in
  x86_64 | amd64) arch=x64 ;;
  aarch64 | arm64) arch=arm64 ;;
  *) die "unsupported architecture '$arch'" ;;
  esac

  if [ "$os" = linux ] && { ldd --version 2>&1 || true; } | grep -qi musl; then
    die "musl libc (Alpine) is not supported by the prebuilt binary; use a glibc distro or the npm build"
  fi

  tmp=$(mktemp -d "${TMPDIR:-/tmp}/cloudreve-cli.XXXXXX") || die "could not create a temp directory"
  trap cleanup EXIT INT TERM HUP

  if [ -z "$version" ]; then
    version=$(latest_version)
  fi
  valid_version "$version" || die "invalid version '$version' (expected X.Y.Z)"

  tag="cli-v$version"
  asset="cloudreve-cli-$version-$os-$arch.tar.gz"
  say "Installing Cloudreve CLI $version ($os-$arch)"

  if ! fetch "$BASE_URL/$tag/$asset" "$tmp/$asset" 2>/dev/null; then
    if [ "$os" = macos ] && [ "$arch" = arm64 ]; then
      # Only x64 is published; Apple Silicon runs it through Rosetta 2.
      arch -x86_64 /usr/bin/true >/dev/null 2>&1 ||
        die "no arm64 build is published and Rosetta 2 is missing: softwareupdate --install-rosetta"
      warn "no native arm64 build; using the x64 build under Rosetta 2"
      asset="cloudreve-cli-$version-$os-x64.tar.gz"
      fetch "$BASE_URL/$tag/$asset" "$tmp/$asset" || die "could not download $BASE_URL/$tag/$asset"
    else
      die "no $os-$arch build in release $tag ($BASE_URL/$tag/$asset)"
    fi
  fi
  fetch "$BASE_URL/$tag/$asset.sha256" "$tmp/$asset.sha256" ||
    die "could not download the checksum for $asset"

  want=$(cut -d ' ' -f 1 "$tmp/$asset.sha256" | head -n 1)
  case "$want" in
  *[!0-9a-f]* | "") die "malformed checksum file for $asset" ;;
  esac
  [ "${#want}" -eq 64 ] || die "malformed checksum file for $asset"
  got=$(sha256_of "$tmp/$asset")
  [ "$got" = "$want" ] || die "checksum mismatch for $asset (expected $want, got $got)"

  mkdir "$tmp/x"
  tar -xzf "$tmp/$asset" -C "$tmp/x" || die "could not extract $asset"
  [ -f "$tmp/x/cloudreve-cli" ] && [ -f "$tmp/x/cr" ] || die "archive is missing the expected binaries"

  mkdir -p "$dir" || die "could not create $dir"

  # `cr` is also the CodeRabbit CLI alias; never replace a binary that is not ours.
  install_cr=1
  if [ -e "$dir/cr" ] || [ -L "$dir/cr" ]; then
    if same_file "$dir/cr" "$dir/cloudreve-cli" || [ "$force" = 1 ]; then
      :
    else
      install_cr=0
    fi
  fi

  place "$tmp/x/cloudreve-cli" "$dir/cloudreve-cli"
  if [ "$install_cr" = 1 ]; then
    place "$tmp/x/cr" "$dir/cr"
  else
    warn "$dir/cr already exists and is not the Cloudreve CLI; left untouched (use cloudreve-cli, or --force)"
  fi

  installed=$("$dir/cloudreve-cli" --version 2>/dev/null || true)
  [ "$installed" = "cr $version" ] || die "installed binary reports '$installed', expected 'cr $version'"
  say "Installed cloudreve-cli $version to $dir"

  case ":${PATH:-}:" in
  *":$dir:"*) ;;
  *) say "Add it to your PATH:  export PATH=\"$dir:\$PATH\"" ;;
  esac
  say "Next:  cloudreve-cli auth login --server https://your-cloudreve.example"
}

main "$@"
