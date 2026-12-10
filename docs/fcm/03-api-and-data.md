# 03 API・データ設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

> [!CAUTION]
> 🔴 **重要** — 送信は方式 A（トピック）/ B（トークン一括）の両方に対応する（[01 §4.5](01-webpush-subscribe-site.md#45-ファンアウト1-通知--多数の購読者)）。
> 方式 A 用に `subscription.topic_synced`（トピック購読反映済フラグ）を持つ: `🟡［TBD: 列名・再同期バッチ ］`

## 1. 公開 API（認証なし）

| メソッド | パス | 用途 | リクエスト | レスポンス |
|---|---|---|---|---|
| GET | `/api/channels` | 有効チャネル一覧 | — | `[{id, name, description}]` |
| POST | `/api/clients/sync` | クライアントとトークンの紐付け・更新 | `{clientId, token, userAgent}` | `204` |
| GET | `/api/subscriptions` | 自分の購読状態 | `?clientId=` + ヘッダ `X-FCM-Token` | `{subscribed: ["news", ...]}` |
| POST | `/api/subscriptions` | 購読登録 | `{clientId, token, channelId}` | `201` / `409`（既存） |
| DELETE | `/api/subscriptions/{channelId}` | 購読解除 | `?clientId=` + ヘッダ `X-FCM-Token` | `204` / `404` |
| DELETE | `/api/subscriptions` | 全解除 | `?clientId=` + ヘッダ `X-FCM-Token` | `204` |
| POST | `/api/test-push` | 自分宛テスト通知 | `{clientId, token}` | `202` |

> [!CAUTION]
> 🔴 **重要**
> - 解除・状態取得は `clientId` と `token` の **組一致** を必須にし、clientId 推測による他人の操作を防ぐ。
> - トークンを URL クエリに載せない（アクセスログに残る）。ヘッダ or ボディで送る。
> - エラー応答形式: `🟡［TBD: 例 RFC 9457 Problem Details ］`

## 2. 管理 API（Digest 認証）

| メソッド | パス | 用途 |
|---|---|---|
| GET/POST/PUT/DELETE | `/admin/api/channels[/{id}]` | チャネル CRUD |
| GET | `/admin/api/subscriptions` | 購読一覧（`?channelId=&page=&size=`） |
| DELETE | `/admin/api/subscriptions/{id}` | 購読削除 |
| POST | `/admin/api/send` | 通知送信 `{mode: "topic"\|"tokens", target: {type: "channel"\|"client", id}, title, body, url}` |
| GET | `/admin/api/history` | 送信履歴 |
| POST | `/admin/api/maintenance/cleanup` | 無効トークン削除 |

## 3. データモデル

```mermaid
erDiagram
  channel ||--o{ subscription : has
  client  ||--o{ subscription : has
  send_job ||--o{ send_result : has
  client {
    uuid id PK
    text fcm_token "UNIQUE"
    text user_agent
    timestamptz token_updated_at
    timestamptz created_at
    boolean invalid "送信失敗で true"
  }
  channel {
    varchar id PK "例 news"
    text name
    text description
    int sort_order
    boolean enabled
    timestamptz deleted_at "論理削除"
  }
  subscription {
    bigserial id PK
    uuid client_id FK
    varchar channel_id FK
    timestamptz created_at
  }
  send_job {
    uuid id PK
    text target_type "channel|client"
    text target_id
    text title
    text body
    text url
    text sent_by "管理者名"
    timestamptz sent_at
    int success_count
    int failure_count
  }
  send_result {
    bigserial id PK
    uuid job_id FK
    uuid client_id
    text status "success|failure"
    text error_code "例 UNREGISTERED"
  }
```

- `subscription` は `(client_id, channel_id)` に UNIQUE 制約。
- `client.fcm_token` は UNIQUE。同一トークンが別 clientId で来た場合: `🟡［TBD: 例 新しい clientId に付け替え ］`

> [!WARNING]
> 🟡 **あとで設計**
> - マイグレーションツール: `🟡［TBD: 例 Flyway ］`
> - データ保持期間（送信履歴・無効クライアント）: `🟡［TBD: 例 90 日で削除 ］`
> - 初期データ（チャネル）投入方法: `🟡［TBD: 例 Flyway の V2__seed.sql ］`

## 4. FCM 送信処理

方式 B（トークン一括）:

1. 対象クライアントのトークンを抽出（`invalid = false`）
2. Admin SDK `sendEachForMulticast()` で **500 件ずつ** 送信（✅ SDK 9.12.0 で上限 500 を確認。`sendMulticast` は非推奨）
3. 応答を `send_result` に保存
4. `UNREGISTERED` / `INVALID_ARGUMENT` のトークンは `client.invalid = true`

方式 A（トピック）:

1. `send(Message.builder().setTopic("ch_" + channelId)...)` を 1 回
2. `send_job` に記録（`success_count` / `failure_count` は取得不可のため NULL）
3. 購読・解除時に `subscribeToTopic` / `unsubscribeFromTopic`（✅ 1 回最大 1000 トークン）

> [!CAUTION]
> 🔴 **重要**
> - 旧 FCM Legacy API（サーバキー方式）は廃止済み。**HTTP v1 API（Admin SDK）** を使う。
> - サービスアカウント鍵のパス: `🔴［重要: 例 GOOGLE_APPLICATION_CREDENTIALS=/run/secrets/firebase-sa.json ］`

## 5. 環境変数（案）

| 変数 | 例 | 区分 |
|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://db:5432/fcm` | |
| `SPRING_DATASOURCE_USERNAME` / `PASSWORD` | — | 🔴 |
| `GOOGLE_APPLICATION_CREDENTIALS` | `/run/secrets/firebase-sa.json` | 🔴 |
| `FIREBASE_PROJECT_ID` | `🟡［TBD］` | |
| `FIREBASE_WEB_CONFIG_*` | apiKey / authDomain / messagingSenderId / appId | 🟡 公開値 |
| `FIREBASE_VAPID_PUBLIC_KEY` | `🟡［TBD］` | 公開値 |
| `ADMIN_USERS_FILE` | `/run/secrets/admin-users.txt` | 🔴 |
| `ADMIN_DIGEST_REALM` | `fcm-admin` | 🔴 |
| `ADMIN_DIGEST_KEY` | — | 🔴 nonce 署名キー。未設定だと起動失敗 |
| `PUBLIC_BASE_URL` | `🟡［TBD: 例 https://push.example.com ］` | |

## 6. compose.yaml（抜粋・案）

```yaml
services:
  proxy:
    image: caddy:🟡TBD
    ports: ["80:80", "443:443"]
    volumes:
      - ./proxy/Caddyfile:/etc/caddy/Caddyfile:ro
    networks: [fcm-net]
  app:
    build: ./app
    env_file: .env
    secrets: [firebase-sa, admin-users]
    depends_on:
      db: { condition: service_healthy }
    networks: [fcm-net]
  db:
    image: postgres:🟡TBD
    environment:
      POSTGRES_DB: fcm
      POSTGRES_USER: ${DB_USER}
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes: [db-data:/var/lib/postgresql/data]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${DB_USER}"]
    networks: [fcm-net]

secrets:
  firebase-sa: { file: ./secrets/firebase-sa.json }
  admin-users: { file: ./secrets/admin-users.txt }

volumes:
  db-data:
networks:
  fcm-net:
```

```
# Caddyfile（案）
🟡TBD_DOMAIN {
    @sw path /firebase-messaging-sw.js
    header @sw Cache-Control "no-cache"
    # 🟡 TBD: /admin のIP制限
    reverse_proxy app:8080
}
```
