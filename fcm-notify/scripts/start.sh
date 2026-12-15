#!/usr/bin/env bash
# 受信ページと管理サーバーを起動する。
# Codespaces では、受信ページのポートだけを Public にし、管理画面は Private のままにする
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f .env ] || cp .env.example .env
# .env の値（JSON を含むため source はしない）。環境変数があればそちらを優先する
conf() { local v="${!1:-}"; [ -n "$v" ] || v=$(sed -n "s/^$1=//p" .env | tail -1); echo "${v:-$2}"; }

run=$(conf ADMIN_RUN admin)
case "$run" in admin|admin-tomcat) ;; *) echo "ADMIN_RUN は admin か admin-tomcat を指定してください: $run" >&2; exit 1 ;; esac
port=$(conf APP_PORT 8090)
admin_port=$(conf ADMIN_PORT 8091)

site_url="http://localhost:$port/"
admin_url="http://localhost:$admin_port/"
if [ -n "${CODESPACE_NAME:-}" ]; then
  domain="${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-app.github.dev}"
  site_url="https://$CODESPACE_NAME-$port.$domain/"
  admin_url="https://$CODESPACE_NAME-$admin_port.$domain/"
  export APP_ORIGIN="${admin_url%/}"
fi

# 両方を指定して、前回と違う動かし方のコンテナが残らないようにする
other=$([ "$run" = admin ] && echo admin-tomcat || echo admin)
docker compose --profile "$other" rm -sf "$other" >/dev/null 2>&1 || true
docker compose --profile "$run" up -d --build

if [ -n "${CODESPACE_NAME:-}" ] && [ "$(conf NOTIFY_PUBLIC true)" = true ]; then
  gh codespace ports visibility "$port:public" -c "$CODESPACE_NAME" \
    || echo "ポート $port を Public にできませんでした。「ポート」タブで変更してください" >&2
fi

echo "受信ページ: $site_url"
echo "管理画面:   $admin_url"
echo "ワンタイムパスワードの確認: docker compose -f fcm-notify/compose.yaml logs $run"
