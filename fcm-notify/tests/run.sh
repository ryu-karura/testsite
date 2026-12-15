#!/usr/bin/env bash
# fcm-notify の E2E テスト。使い方: bash tests/run.sh python|php|java|java-tomcat
# Docker のみ必要（Playwright は公式イメージ内で実行）。指定バックエンドの認証状態 volume は初期化される。
set -euo pipefail
cd "$(dirname "$0")/.."

B=${1:?usage: tests/run.sh python|php|java|java-tomcat}
PW_IMAGE=mcr.microsoft.com/playwright:v1.66.0-noble
dc() { docker compose --profile "$B" --profile test "$@"; }
# 入口: 利用者用 PUB と管理者用 ADM。Java の単独起動だけは管理者用が別プロセス（別ポート）
PUB=http://localhost:8090
if [ "$B" = java ]; then ADM=http://localhost:8091; SVC="java java-admin"; ASVC=java-admin
else ADM=http://localhost:8090/admin; SVC=$B; ASVC=$B; fi
fails=0
check() { if eval "$2"; then echo "PASS [$B] $1"; else echo "FAIL [$B] $1"; fails=$((fails + 1)); fi; }
wait_up() { for _ in $(seq 1 90); do curl -sf -o /dev/null "$ADM/login.html" && curl -sf -o /dev/null "$PUB/" && return 0; sleep 2; done; echo "backend did not start"; dc logs $SVC | tail -30; exit 1; }
logs() { docker compose --profile "$B" logs --no-log-prefix "$ASVC" 2>&1; }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
mails() { curl -s http://localhost:8025/api/v1/messages | grep -o '"total":[0-9]*' | cut -d: -f2; }

export SMTP_URL=smtp://mailpit:1025 ADMIN_EMAIL=owner@example.com MAIL_FROM='fcm-notify <noreply@example.com>' ADMIN_PASS=
docker compose --profile python --profile php --profile java --profile java-tomcat --profile test down -v >/dev/null 2>&1 || true
dc up -d mailpit >/dev/null 2>&1 && sleep 2
dc up -d --build $SVC >/dev/null 2>&1
wait_up
sleep 2
check "startup OTP mail sent (no passkeys)" '[ "$(mails)" -ge 1 ]'

# 利用者用の入口に管理画面の手がかりが無いこと、入口ごとに API が分かれていること
check "public: / is the subscribe page" 'curl -s "$PUB/" | grep -q "通知の受信"'
check "public: no admin wording" '! curl -s "$PUB/" | grep -q -e 管理 -e login -e admin'
for p in /login.html /login.js /index.html /app.js /vendor/index.umd.min.js /auth/info /api/status /api/history; do
  check "public: $p -> 404" '[ "$(code "$PUB$p")" = 404 ]'
done
check "public: POST /api/notify -> 404" '[ "$(code -X POST "$PUB/api/notify")" = 404 ]'
check "public: POST /auth/otp/send -> 404" '[ "$(code -X POST "$PUB/auth/otp/send")" = 404 ]'
check "admin: no subscribe page" '[ "$(code "$ADM/subscribe.html")" != 200 ]'
for p in /config.js /firebase-messaging-sw.js; do
  check "admin: $p -> 404" '[ "$(code "$ADM$p")" = 404 ]'
done
check "admin: POST /api/subscribe -> 404" '[ "$(code -X POST "$ADM/api/subscribe")" = 404 ]'
check "admin: login page open" '[ "$(code "$ADM/login.html")" = 200 ]'

run_pw() { docker run --rm --network host -e BACKEND="$B" -e BASE_URL="$ADM" -e PHASE="$1" -v "$PWD/tests/e2e:/work" -w /work "$PW_IMAGE" \
  sh -c 'npm ci --silent --no-audit --no-fund >/dev/null 2>&1 && node e2e.mjs'; }
run_pw 1 || fails=$((fails + 1))

before=$(mails)
dc up -d --force-recreate $SVC >/dev/null 2>&1
wait_up
sleep 2
check "no startup OTP mail when a passkey exists" '[ "$(mails)" = "$before" ]'
run_pw 2 || fails=$((fails + 1))

# SMTP_URL が不正でもパスワードをログに出さない
SMTP_URL='smtps://someone@gmail.com:leakcheck-secret' dc up -d --force-recreate $SVC >/dev/null 2>&1
wait_up
sleep 2
check "invalid SMTP_URL reported" 'logs | grep -q "SMTP_URL の形式が不正"'
check "SMTP password never logged" '! logs | grep -q leakcheck-secret'
check "OTP falls back to log" 'logs | grep -q "OTP をログ"'

# Basic 認証モード
ADMIN_PASS=t dc up -d --force-recreate $SVC >/dev/null 2>&1
wait_up
check "basic: no auth -> 401" '[ "$(code "$ADM/")" = 401 ]'
check "basic: wrong pass -> 401" '[ "$(code -u admin:x "$ADM/api/status")" = 401 ]'
check "basic: ok -> 200" '[ "$(code -u admin:t "$ADM/api/status")" = 200 ]'
check "basic: notify works" '[ "$(code -u admin:t -H "Content-Type: application/json" -d "{\"title\":\"t\"}" "$ADM/api/notify")" = 200 ]'
check "basic: status reports backend" 'curl -s -u admin:t "$ADM/api/status" | grep -q "\"backend\": *\"${B%-tomcat}\""'
check "basic: public entry asks no password" '[ "$(code "$PUB/")" = 200 ]'
check "basic: public entry hides status" '[ "$(code -u admin:t "$PUB/api/status")" = 404 ]'

dc down >/dev/null 2>&1
echo "== $B: $([ $fails = 0 ] && echo ALL PASS || echo "$fails FAILED")"
exit $fails
