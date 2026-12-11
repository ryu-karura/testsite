#!/usr/bin/env bash
# s3-share-notify を Docker で起動する（Codespaces の postStartCommand からも呼ばれる）
set -euo pipefail
cd "$(dirname "$0")/.."

[ -f .env ] || cp .env.example .env

envval() { grep -E "^$1=" .env | tail -1 | cut -d= -f2- || true; }

port=$(envval APP_PORT); port=${port:-8090}
public=$(envval SHARE_PUBLIC); public=${public:-true}

# ブラウザから見た origin（パスキーの RP ID に使う）
if [ "${CODESPACES:-}" = "true" ]; then
  export APP_ORIGIN="https://${CODESPACE_NAME}-${port}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
  # OTP メールの宛先: ADMIN_EMAIL（secret / .env）が無ければ GitHub プロフィールの公開メール
  if [ -z "${ADMIN_EMAIL:-}" ] && [ -z "$(envval ADMIN_EMAIL)" ]; then
    OWNER_EMAIL=$(gh api user --jq '.email // empty' 2>/dev/null || true)
    export OWNER_EMAIL
    [ -n "$OWNER_EMAIL" ] || echo "GitHub の公開メールを取得できませんでした。Codespaces secrets に ADMIN_EMAIL を登録してください。" >&2
  fi
  export GITHUB_USER="${GITHUB_USER:-}"
else
  export APP_ORIGIN="${APP_ORIGIN:-http://localhost:${port}}"
fi

# docker-in-docker の起動直後はデーモンが未準備のことがあるので待つ
for _ in $(seq 1 30); do
  docker info >/dev/null 2>&1 && break
  sleep 2
done

docker compose up -d --build
docker compose ps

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
      echo "外部公開しました: ${url}/  （受信ページ: ${url}/subscribe.html）"
    else
      echo "Public への変更に失敗しました。「ポート」タブで ${port} を右クリック → ポートの表示範囲 → Public に変更してください。" >&2
    fi
  else
    echo "管理画面（Private）: ${url}/"
  fi
else
  echo "管理画面: http://localhost:${port}/"
fi

if [ -z "$(envval ADMIN_PASS)" ] && [ -z "${ADMIN_PASS:-}" ]; then
  echo "管理画面: ワンタイムパスワード + パスキー認証（OTP はメール、メール未設定ならログ: docker compose logs app）"
else
  echo "管理画面: Basic 認証（ユーザー $(envval ADMIN_USER)、パスワードは .env の ADMIN_PASS）"
fi
