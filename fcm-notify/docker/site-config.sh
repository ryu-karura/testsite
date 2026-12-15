#!/bin/sh
# site/config.js を配信用に写す。環境変数に Web アプリ設定・VAPID 鍵があれば、その値で上書きする
set -eu
cp /site/config.js /tmp/config.js
chmod u+w /tmp/config.js
if [ -n "${FIREBASE_WEB_CONFIG:-}" ]; then
  printf '\nself.FCM_NOTIFY_CONFIG.firebase = %s;\n' "$FIREBASE_WEB_CONFIG" >> /tmp/config.js
fi
if [ -n "${FCM_VAPID_KEY:-}" ]; then
  printf '\nself.FCM_NOTIFY_CONFIG.vapidKey = "%s";\n' "$FCM_VAPID_KEY" >> /tmp/config.js
fi
