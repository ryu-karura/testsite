#!/usr/bin/env bash
# fcm-notify の E2E テスト。使い方: bash tests/run.sh python|php|java|java-tomcat
# Docker のみ必要（Playwright は公式イメージ内で実行）。指定バックエンドの認証状態 volume は初期化される。
set -euo pipefail
cd "$(dirname "$0")/.."

B=${1:?usage: tests/run.sh python|php|java|java-tomcat}
PW_IMAGE=mcr.microsoft.com/playwright:v1.66.0-noble
dc() { docker compose --profile "$B" --profile test "$@"; }
fails=0
check() { if eval "$2"; then echo "PASS [$B] $1"; else echo "FAIL [$B] $1"; fails=$((fails + 1)); fi; }
wait_up() { for _ in $(seq 1 90); do curl -sf -o /dev/null http://localhost:8090/login.html && return 0; sleep 2; done; echo "backend did not start"; dc logs "$B" | tail -30; exit 1; }
logs() { docker compose --profile "$B" logs --no-log-prefix "$B" 2>&1; }
mails() { curl -s http://localhost:8025/api/v1/messages | grep -o '"total":[0-9]*' | cut -d: -f2; }

export SMTP_URL=smtp://mailpit:1025 ADMIN_EMAIL=owner@example.com MAIL_FROM='fcm-notify <noreply@example.com>' ADMIN_PASS=
docker compose --profile python --profile php --profile java --profile java-tomcat --profile test down -v >/dev/null 2>&1 || true
dc up -d mailpit >/dev/null 2>&1 && sleep 2
dc up -d --build "$B" >/dev/null 2>&1
wait_up
sleep 2
check "startup OTP mail sent (no passkeys)" '[ "$(mails)" -ge 1 ]'

run_pw() { docker run --rm --network host -e BACKEND="$B" -e PHASE="$1" -v "$PWD/tests/e2e:/work" -w /work "$PW_IMAGE" \
  sh -c 'npm ci --silent --no-audit --no-fund >/dev/null 2>&1 && node e2e.mjs'; }
run_pw 1 || fails=$((fails + 1))

before=$(mails)
dc up -d --force-recreate "$B" >/dev/null 2>&1
wait_up
sleep 2
check "no startup OTP mail when a passkey exists" '[ "$(mails)" = "$before" ]'
run_pw 2 || fails=$((fails + 1))

# SMTP_URL が不正でもパスワードをログに出さない
SMTP_URL='smtps://someone@gmail.com:leakcheck-secret' dc up -d --force-recreate "$B" >/dev/null 2>&1
wait_up
sleep 2
check "invalid SMTP_URL reported" 'logs | grep -q "SMTP_URL の形式が不正"'
check "SMTP password never logged" '! logs | grep -q leakcheck-secret'
check "OTP falls back to log" 'logs | grep -q "OTP をログ"'

# Basic 認証モード
ADMIN_PASS=t dc up -d --force-recreate "$B" >/dev/null 2>&1
wait_up
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
check "basic: no auth -> 401" '[ "$(code http://localhost:8090/)" = 401 ]'
check "basic: wrong pass -> 401" '[ "$(code -u admin:x http://localhost:8090/api/status)" = 401 ]'
check "basic: ok -> 200" '[ "$(code -u admin:t http://localhost:8090/api/status)" = 200 ]'
check "basic: notify works" '[ "$(code -u admin:t -H "Content-Type: application/json" -d "{\"title\":\"t\"}" http://localhost:8090/api/notify)" = 200 ]'
check "basic: status reports backend" 'curl -s -u admin:t http://localhost:8090/api/status | grep -q "\"backend\": *\"${B%-tomcat}\""'

dc down >/dev/null 2>&1
echo "== $B: $([ $fails = 0 ] && echo ALL PASS || echo "$fails FAILED")"
exit $fails
