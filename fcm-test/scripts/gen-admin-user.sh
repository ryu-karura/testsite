#!/bin/sh
# Digest 認証用の管理者行（user:realm:HA1）を出力する。
# 使い方: scripts/gen-admin-user.sh <user> [realm] >> secrets/admin-users.txt  （パスワードは対話入力）
set -eu
USER_NAME="${1:?usage: $0 <user> [realm]}"
REALM="${2:-fcm-admin}"
printf "password: " >&2
stty -echo 2>/dev/null || true
read -r PASS
stty echo 2>/dev/null || true
echo >&2
HA1=$(printf '%s' "$USER_NAME:$REALM:$PASS" | openssl md5 -r | cut -d' ' -f1)
echo "$USER_NAME:$REALM:$HA1"
