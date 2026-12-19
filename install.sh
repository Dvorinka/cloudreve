#!/bin/sh
# install.sh — one-command easy install of Cloudreve (server + CLI), any OS.
#
#   curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/install.sh | sh
#
# What it does:
#   1. Detects OS / arch
#   2. Checks for Docker + Docker Compose (guides you to install if missing)
#   3. Writes a docker-compose.yml (postgres + redis + cloudreve) unless one exists,
#      swapping an upstream cloudreve/cloudreve image to this fork if present
#   4. Pulls images and starts the stack
#   5. Installs the cloudreve-cli / cr terminal client
#
# Migration-only (no install): see migrate.sh
# CLI-only (no server): see cli/install.sh
set -eu

IMAGE="ghcr.io/dvorinka/cloudreve:latest"
COMPOSE_FILE="docker-compose.yml"
CLI_INSTALL_URL="https://raw.githubusercontent.com/Dvorinka/cloudreve/master/cli/install.sh"

say() { printf '%s\n' "$*"; }
warn() { printf 'warning: %s\n' "$*" >&2; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

# --- OS / arch detection ---
os=$(uname -s | tr '[:upper:]' '[:lower:]')
arch=$(uname -m)
case "$os" in
  linux*) os=linux ;;
  darwin*) os=macos ;;
  msys*|mingw*|cygwin*|windows*) os=windows ;;
  *) die "unsupported OS: $os" ;;
esac
case "$arch" in
  x86_64|amd64) arch=x64 ;;
  aarch64|arm64) arch=arm64 ;;
  *) die "unsupported arch: $arch" ;;
esac

say "Cloudreve easy install ($os-$arch)"

# --- Docker check ---
if ! have docker; then
  warn "Docker is not installed."
  case "$os" in
    linux) say "Install Docker Engine: https://docs.docker.com/engine/install/" ;;
    macos) say "Install Docker Desktop: https://docs.docker.com/desktop/install/mac-install/" ;;
    windows) say "Install Docker Desktop (WSL2 backend): https://docs.docker.com/desktop/install/windows-install/" ;;
  esac
  die "install Docker, then re-run this script"
fi

# --- Compose check ---
if docker compose version >/dev/null 2>&1; then
  COMPOSE="docker compose"
elif have docker-compose; then
  COMPOSE="docker-compose"
else
  die "Docker Compose is not available. Install the compose plugin, then re-run."
fi

say "Using $COMPOSE"

# --- Write / adapt compose file ---
if [ ! -f "$COMPOSE_FILE" ]; then
  cat > "$COMPOSE_FILE" <<'EOF'
services:
  cloudreve:
    image: ghcr.io/dvorinka/cloudreve:latest
    container_name: cloudreve-backend
    depends_on:
      - postgresql
      - redis
    restart: unless-stopped
    ports:
      - 5212:5212
      - 6888:6888
      - 6888:6888/udp
    environment:
      - CR_CONF_Database.Type=postgres
      - CR_CONF_Database.Host=postgresql
      - CR_CONF_Database.User=cloudreve
      - CR_CONF_Database.Name=cloudreve
      - CR_CONF_Database.Port=5432
      - CR_CONF_Database.MaxOpenConns=200
      - CR_CONF_Redis.Server=redis:6379
    volumes:
      - backend_data:/cloudreve/data

  postgresql:
    image: postgres:17
    container_name: postgresql
    restart: unless-stopped
    environment:
      - POSTGRES_USER=cloudreve
      - POSTGRES_DB=cloudreve
      - POSTGRES_HOST_AUTH_METHOD=trust
    volumes:
      - database_postgres:/var/lib/postgresql/data

  redis:
    image: redis:latest
    container_name: redis
    restart: unless-stopped
    volumes:
      - redis_data:/data

volumes:
  backend_data:
  database_postgres:
  redis_data:
EOF
  say "Wrote $COMPOSE_FILE"
elif grep -q "cloudreve/cloudreve" "$COMPOSE_FILE"; then
  cp "$COMPOSE_FILE" "$COMPOSE_FILE.bak"
  sed -i "s|image: *cloudreve/cloudreve:[^ ]*|image: $IMAGE|" "$COMPOSE_FILE"
  say "Switched existing compose image to $IMAGE (backup: $COMPOSE_FILE.bak)"
else
  say "Using existing $COMPOSE_FILE"
fi

# --- Start stack ---
say "Starting Cloudreve stack..."
$COMPOSE pull
$COMPOSE up -d

say "Cloudreve is starting at http://localhost:5212"

# --- Install CLI (best-effort; never fail the whole install for it) ---
say "Installing Cloudreve CLI (cr / cloudreve-cli)..."
if have curl; then
  curl -fsSL "$CLI_INSTALL_URL" | sh || warn "CLI install failed; install manually: cli/install.sh"
elif have wget; then
  wget -qO- "$CLI_INSTALL_URL" | sh || warn "CLI install failed; install manually: cli/install.sh"
else
  warn "curl/wget not found; skipping CLI install. Install manually: cli/install.sh"
fi

say "Done. Open http://localhost:5212   |   CLI: cr --help   |   migrate: sh migrate.sh"
