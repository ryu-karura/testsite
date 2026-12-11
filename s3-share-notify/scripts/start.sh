#!/usr/bin/env bash
# s3-share-notify を Docker で起動する（Codespaces の postStartCommand からも呼ばれる）
set -euo pipefail
cd "$(dirname "$0")/.."

[ -f .env ] || cp .env.example .env

# docker-in-docker の起動直後はデーモンが未準備のことがあるので待つ
for _ in $(seq 1 30); do
  docker info >/dev/null 2>&1 && break
  sleep 2
done

docker compose up -d --build
docker compose ps
echo "管理画面: http://localhost:${APP_PORT:-8090}/ （Codespaces では「ポート」タブの転送 URL を開く）"
