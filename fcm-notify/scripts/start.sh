#!/usr/bin/env bash
# fcm-notify を Docker で起動する（Codespaces の postStartCommand からも呼ばれる）
# 使い方: bash scripts/start.sh [python|php|java|java-tomcat]（省略時は .env の BACKEND）
set -euo pipefail
cd "$(dirname "$0")/.."

[ -f .env ] || cp .env.example .env

envval() { grep -E "^$1=" .env | tail -1 | cut -d= -f2- || true; }

backend=${1:-${BACKEND:-$(envval BACKEND)}}; backend=${backend:-python}
case "$backend" in python|php|java|java-tomcat) ;; *) echo "BACKEND は python|php|java|java-tomcat: $backend" >&2; exit 1 ;; esac
port=$(envval APP_PORT); port=${port:-8090}
# Java の単独起動だけは管理者用の入口を別ポートで起動する
aport=$(envval ADMIN_PORT); aport=${aport:-8091}
if [ "$backend" = java ]; then services="java java-admin"; else services=$backend; fi
public=$(envval NOTIFY_PUBLIC); public=${public:-true}

# ブラウザから見た origin（パスキーの RP ID に使う）
if [ "${CODESPACES:-}" = "true" ]; then
  export APP_ORIGIN="https://${CODESPACE_NAME}-${port}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
  export ADMIN_ORIGIN="https://${CODESPACE_NAME}-${aport}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
  # OTP メールの宛先: ADMIN_EMAIL（secret / .env）が無ければ GitHub プロフィールの公開メール
  if [ -z "${ADMIN_EMAIL:-}" ] && [ -z "$(envval ADMIN_EMAIL)" ]; then
    OWNER_EMAIL=$(gh api user --jq '.email // empty' 2>/dev/null || true)
    export OWNER_EMAIL
    [ -n "$OWNER_EMAIL" ] || echo "GitHub の公開メールを取得できませんでした。Codespaces secrets に ADMIN_EMAIL を登録してください。" >&2
  fi
  export GITHUB_USER="${GITHUB_USER:-}"
else
  export APP_ORIGIN="${APP_ORIGIN:-http://localhost:${port}}"
  export ADMIN_ORIGIN="${ADMIN_ORIGIN:-http://localhost:${aport}}"
fi

# docker-in-docker の起動直後はデーモンが未準備のことがあるので待つ
for _ in $(seq 1 30); do
  docker info >/dev/null 2>&1 && break
  sleep 2
done

# 別のバックエンドが動いていれば止めてから起動する（ポートが同じため）
docker compose --profile python --profile php --profile java --profile java-tomcat down --remove-orphans >/dev/null 2>&1 || true
docker compose --profile "$backend" up -d --build $services
docker compose --profile "$backend" ps

# 管理者用の入口: Java の単独起動は別ポート、それ以外は /admin/
if [ "$backend" = java ]; then ports="$port $aport"; else ports=$port; fi
if [ "${CODESPACES:-}" = "true" ]; then
  url="https://${CODESPACE_NAME}-${port}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
  if [ "$backend" = java ]; then admin_url="https://${CODESPACE_NAME}-${aport}.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}/"; else admin_url="${url}/admin/"; fi
  if [ "$public" = "true" ]; then
    # ポート転送が登録されるまで少し待ってから Public に変更する
    for p in $ports; do
      ok=false
      for _ in $(seq 1 15); do
        if gh codespace ports visibility "${p}:public" -c "$CODESPACE_NAME" >/dev/null 2>&1; then ok=true; break; fi
        sleep 4
      done
      $ok || echo "ポート ${p} の Public への変更に失敗しました。「ポート」タブで ${p} を右クリック → ポートの表示範囲 → Public に変更してください。" >&2
    done
    echo "外部公開しました。"
  fi
else
  url="http://localhost:${port}"
  if [ "$backend" = java ]; then admin_url="http://localhost:${aport}/"; else admin_url="${url}/admin/"; fi
fi
echo "受信ページ（利用者用）: ${url}/"
echo "管理画面（管理者用）  : ${admin_url}"

asvc=$backend; [ "$backend" = java ] && asvc=java-admin
echo "バックエンド: ${backend}"
if [ -z "$(envval ADMIN_PASS)" ] && [ -z "${ADMIN_PASS:-}" ]; then
  echo "管理画面: ワンタイムパスワード + パスキー認証（OTP はメール、メール未設定ならログ: docker compose --profile ${backend} logs ${asvc}）"
else
  echo "管理画面: Basic 認証（パスワードは ADMIN_PASS）"
fi
