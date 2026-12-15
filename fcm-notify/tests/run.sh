#!/usr/bin/env bash
# fcm-notify の自動テスト。使い方: bash tests/run.sh [admin|admin-tomcat]
# Docker だけで動く。Firebase には接続せず、Firestore エミュレータと偽の FCM を使う。
# 普段の起動（scripts/start.sh）とは別の名前・ポート・データで動かす
set -euo pipefail
cd "$(dirname "$0")/.."

RUN=${1:-admin}
export APP_PORT=18090 ADMIN_PORT=18091 APP_ORIGIN=http://localhost:18091 APP_BIND=127.0.0.1
export ADMIN_PASS= OTP_DELIVERY=log FCM_VAPID_KEY=test
export FIREBASE_WEB_CONFIG='{"apiKey":"k","projectId":"demo-test","messagingSenderId":"1","appId":"1:1:web:1"}'
FCM_SERVICE_ACCOUNT_JSON=$(docker run --rm node:22-alpine node -e '
  const { privateKey } = require("crypto").generateKeyPairSync("rsa", { modulusLength: 2048, privateKeyEncoding: { type: "pkcs8", format: "pem" }, publicKeyEncoding: { type: "spki", format: "pem" } });
  console.log(JSON.stringify({ type: "service_account", project_id: "demo-test", private_key_id: "test", private_key: privateKey, client_email: "t@demo-test.iam.gserviceaccount.com", client_id: "1", token_uri: "http://fake:9000/token" }))')
export FCM_SERVICE_ACCOUNT_JSON
dc() { docker compose --env-file /dev/null -p fcm-notify-test -f compose.yaml -f tests/compose.test.yaml --profile "$RUN" "$@"; }
fails=0
check() { if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; fails=$((fails + 1)); fi; }
wait_http() { for _ in $(seq 1 90); do curl -s -o /dev/null "$1" && return 0; sleep 1; done; echo "起動しない: $1"; dc logs | tail -40; exit 1; }
logs() { dc logs --no-log-prefix "$RUN" 2>&1; }
log_pid=
cleanup() { [ -z "$log_pid" ] || kill "$log_pid" 2>/dev/null || true; dc down -v >/dev/null 2>&1 || true; rm -f tests/e2e/.log tests/e2e/.state.json; }
trap cleanup EXIT
pw() { docker run --rm --network host -u "$(id -u):$(id -g)" -e HOME=/tmp -e PHASE="${2:-}" -v "$PWD/tests/e2e:/work" -w /work \
  mcr.microsoft.com/playwright:v1.66.0-noble sh -c "[ -d node_modules ] || npm ci --silent --no-audit --no-fund; node $1.mjs" || fails=$((fails + 1)); }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }

mkdir -p tests/e2e/shots
dc down -v >/dev/null 2>&1 || true
dc up -d --build --quiet-pull >/dev/null 2>&1 || { dc up -d --build; exit 1; }
wait_http http://localhost:18080/; wait_http http://localhost:18091/login.html; wait_http http://localhost:18090/
while true; do logs > tests/e2e/.log.tmp && mv tests/e2e/.log.tmp tests/e2e/.log; sleep 1; done & log_pid=$!

echo "== ルール"; pw rules
echo "== 受信ページ"; pw site
echo "== 管理サーバー"; pw admin 1
check "秘密の値をログに出さない" '! logs | grep -q -e "PRIVATE KEY" -e "Bearer"'
# 今日のバックアップを作り直させてから、データを消し、手順書のとおりに zip から戻す
vol() { docker run --rm -v fcm-notify-test_admin-data:/data alpine sh -c "$1"; }
vol 'rm -rf /data/backup'
dc restart "$RUN" >/dev/null 2>&1; wait_http http://localhost:18091/login.html
for _ in $(seq 1 100); do vol 'ls /data/backup/*.zip' >/dev/null 2>&1 && break; sleep 1; done
dc stop "$RUN" >/dev/null 2>&1
check "バックアップから戻す" "vol 'cd /data && o=\$(stat -c %u:%g auth-state.json) && rm -f fcm-notify.mv.db auth-state.json && unzip -q backup/*.zip && chown \$o fcm-notify.mv.db auth-state.json'"
dc start "$RUN" >/dev/null 2>&1; wait_http http://localhost:18091/login.html
echo "== 再起動と復元の後"; pw admin 2

echo "== 設定"
ADMIN_PASS=himitsu dc up -d --force-recreate "$RUN" >/dev/null 2>&1; wait_http http://localhost:18091/login.html
post() { code -H 'Content-Type: application/json' -d "$2" "http://localhost:18091/$1"; }
check "パスワード: 違えば拒否" '[ "$(post auth/password "{\"password\":\"x\"}")" = 401 ]'
check "パスワード: 正しければログイン" '[ "$(post auth/password "{\"password\":\"himitsu\"}")" = 200 ]'
check "パスワード: ワンタイムパスワードは使えない" '[ "$(post auth/otp/issue "{}")" != 200 ]'
bad() { # 名前 項目=値 期待するエラー
  local out; out=$(dc run --rm -T -e "$2" -e DATA_DIR=/tmp/d "$RUN" 2>&1 & p=$!; sleep 12; docker ps -q --filter name=fcm-notify-test-"$RUN"-run | xargs -r docker kill >/dev/null; wait $p || true)
  check "設定の誤りを知らせる: $1" "grep -q '設定 $3 に誤りがあります' <<<\"\$out\""
}
bad OTP_DELIVERY OTP_DELIVERY=mail OTP_DELIVERY
bad SYNC_MINUTES SYNC_MINUTES=abc SYNC_MINUTES
bad TOPICS_FILE TOPICS_FILE=/nai TOPICS_FILE
bad サービスアカウント鍵 'FCM_SERVICE_ACCOUNT_JSON={"type":"x"}' FCM_SERVICE_ACCOUNT_JSON
FCM_SERVICE_ACCOUNT_JSON= ADMIN_PASS=himitsu dc up -d --force-recreate "$RUN" >/dev/null 2>&1; wait_http http://localhost:18091/login.html
jar=$(mktemp); curl -s -o /dev/null -c "$jar" -H 'Content-Type: application/json' -d '{"password":"himitsu"}' http://localhost:18091/auth/password
check "MOCK: 配信は履歴だけ" 'curl -s -b "$jar" -H "Content-Type: application/json" -d "{\"topic\":\"news\",\"title\":\"t\"}" http://localhost:18091/api/notify | grep -q MOCK'
rm -f "$jar"

echo "== $RUN: $([ $fails = 0 ] && echo すべて成功 || echo "$fails 件失敗")"
exit "$fails"
