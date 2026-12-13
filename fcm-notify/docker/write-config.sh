#!/bin/sh
# Docker 用: 環境変数から config.ini を生成する（Apache は環境変数を CGI に渡さないため）。
# レンタルサーバーでは、この形式の config.ini を手で作って置く（config.sample.ini を参照）。
# 使い方: write-config.sh <config.ini のパス> <所有ユーザー>
set -eu
out=$1
owner=$2
dir=$(dirname "$out")
umask 077
{
  echo "; Docker の起動時に環境変数から生成（手で編集しない）"
  echo "[fcm-notify]"
  for k in APP_ORIGIN DATA_DIR ADMIN_USER ADMIN_PASS SMTP_URL MAIL_FROM ADMIN_EMAIL OWNER_EMAIL GITHUB_USER FCM_TOPIC FCM_VAPID_KEY; do
    eval "v=\${$k:-}"
    [ -n "$v" ] && printf '%s="%s"\n' "$k" "$v"
  done
  # JSON 値は別ファイルに書き出して *_FILE で参照する
  for k in FCM_SERVICE_ACCOUNT_JSON FIREBASE_WEB_CONFIG; do
    eval "v=\${$k:-}"
    if [ -n "$v" ]; then
      f="$dir/$(echo "$k" | tr 'A-Z_' 'a-z-').json"
      printf '%s' "$v" > "$f"
      chown "$owner" "$f"
      printf '%s_FILE="%s"\n' "$k" "$f"
    fi
  done
} > "$out"
chown "$owner" "$out"
