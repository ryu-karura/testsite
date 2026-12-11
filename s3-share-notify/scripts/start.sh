#!/usr/bin/env bash
# s3-share-notify を Docker で起動する（Codespaces の postStartCommand からも呼ばれる）
set -euo pipefail
cd "$(dirname "$0")/.."

[ -f .env ] || cp .env.example .env

# 管理画面のパスワードが未設定ならランダム生成して .env に書き込む
if ! grep -q '^ADMIN_PASS=.' .env; then
  pass=$(od -An -tx1 -N12 /dev/urandom | tr -d ' \n')
  sed -i '/^ADMIN_PASS=/d' .env
  echo "ADMIN_PASS=${pass}" >> .env
  echo "管理画面のパスワードを生成しました（.env の ADMIN_PASS）"
fi
grep -q '^ADMIN_USER=' .env || echo 'ADMIN_USER=admin' >> .env

# docker-in-docker の起動直後はデーモンが未準備のことがあるので待つ
for _ in $(seq 1 30); do
  docker info >/dev/null 2>&1 && break
  sleep 2
done

docker compose up -d --build
docker compose ps

port=$(grep -E '^APP_PORT=' .env | cut -d= -f2 || true); port=${port:-8090}
public=$(grep -E '^SHARE_PUBLIC=' .env | cut -d= -f2 || true); public=${public:-true}

if [ "${CODESPACES:-}" = "true" ]; then
  url="https://${CODESPACE_NAME}-${port}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
  if [ "$public" = "true" ]; then
    # ポート転送が登録されるまで少し待ってから Public に変更する
    ok=false
    for _ in $(seq 1 15); do
      if gh codespace ports visibility "${port}:public" -c "$CODESPACE_NAME" >/dev/null 2>&1; then ok=true; break; fi
      sleep 4
    done
    if $ok; then
      echo "外部公開しました: ${url}/  （管理画面は Basic 認証、受信ページ: ${url}/subscribe.html）"
    else
      echo "Public への変更に失敗しました。「ポート」タブで ${port} を右クリック → ポートの表示範囲 → Public に変更してください。" >&2
    fi
  else
    echo "管理画面（Private）: ${url}/"
  fi
else
  echo "管理画面: http://localhost:${port}/"
fi
