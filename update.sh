#!/usr/bin/env bash
# Pull the latest code from GitHub and restart. Your .env and data/ are untouched.
set -euo pipefail
cd "$(dirname "$0")"
DOCKER="docker"; docker info >/dev/null 2>&1 || DOCKER="sudo docker"
git pull
$DOCKER compose pull ollama
$DOCKER compose up -d --build
set -a; . ./.env; set +a
$DOCKER compose exec -T ollama ollama pull "${OLLAMA_MODEL:-qwen3:4b}"
echo "Updated."
