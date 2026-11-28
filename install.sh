#!/usr/bin/env bash
# MeetNotes installer for Ubuntu 24.04 (ARM64 or x86). Safe to re-run.
set -euo pipefail
cd "$(dirname "$0")"

[ -f .env ] || cp server-settings.example .env
set -a; . ./.env; set +a
mkdir -p data

# 1. Docker
if ! command -v docker >/dev/null 2>&1; then
  echo "==> Installing Docker"
  curl -fsSL https://get.docker.com | sudo sh
  sudo usermod -aG docker "$USER"
fi
DOCKER="docker"
docker info >/dev/null 2>&1 || DOCKER="sudo docker"

# 2. Tailscale (private, end-to-end encrypted network between your phone and this server)
if ! command -v tailscale >/dev/null 2>&1; then
  echo "==> Installing Tailscale"
  curl -fsSL https://tailscale.com/install.sh | sh
fi
if ! sudo tailscale status >/dev/null 2>&1; then
  echo
  echo "==> Connect this server to your Tailscale account:"
  echo "    open the link printed below in a browser and log in with the SAME account as your phone."
  sudo tailscale up --hostname=meetnotes
fi

# 3. Start the app and Ollama
echo "==> Building and starting containers"
$DOCKER compose up -d --build

echo "==> Downloading the minutes model (${OLLAMA_MODEL:-qwen3:4b}); a few GB, be patient"
for i in $(seq 1 30); do
  $DOCKER compose exec -T ollama ollama list >/dev/null 2>&1 && break
  sleep 2
done
$DOCKER compose exec -T ollama ollama pull "${OLLAMA_MODEL:-qwen3:4b}"

echo "==> Downloading the Whisper model"
$DOCKER compose run --rm --no-deps app python -m meetnotes.warmup

# 4. Publish the app over HTTPS, inside your tailnet only
echo
echo "==> Publishing the app on your tailnet (HTTPS)."
echo "    If a link appears asking to enable HTTPS certificates, open it, click Enable, then come back."
sudo tailscale serve --bg http://127.0.0.1:8000
echo
sudo tailscale serve status
echo
echo "All set. Put the https://meetnotes....ts.net address above in the MeetNotes app (Settings),"
echo "or open it in Chrome on any of your Tailscale devices."
echo "Logs: $DOCKER compose logs -f app"
