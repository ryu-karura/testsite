# 02 管理サイト設計（Digest 認証）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 概要

- 利用者向け静的サイトと **同一ドメインの別 URL パス** `/admin` で提供（Caddy が `/admin`・`/admin/*` のみ管理アプリへ転送）。
- 管理アプリは **`/admin` 専用**。それ以外のパスは 403（✅）。
- データは Firestore を Firebase Admin SDK で読み書きする（セキュリティルールの対象外）。
- **HTTP Digest 認証**（RFC 7616）で保護する。

## 2. Digest 認証の実装方式

| 方式 | 内容 | 長所 | 短所 |
|---|---|---|---|
| A. Spring Security（採用案） | `DigestAuthenticationFilter` + `DigestAuthenticationEntryPoint` を `/admin/**` に適用 | アプリ内完結・テストしやすい | MD5 のみ。パスワードを平文 or HA1 で保持する必要 |
| B. Apache httpd 前段 | `mod_auth_digest` + `htdigest` ファイル | 実績・設定のみ | コンテナ追加・Caddy と二段 |
| C. nginx | 標準では非対応（サードパーティモジュール要） | — | 非推奨 |

採用: **A（Spring Security）** ✅ 実装・検証済

> [!CAUTION]
> 🔴 **重要（Digest 認証の性質）**
> - Digest 認証はサーバ側で **平文パスワード または HA1 = MD5(user:realm:password)** を保持する必要がある（bcrypt 等のハッシュは使えない）。
>   保存形式: `🔴［重要: 例 HA1 を secrets ファイルに保存し、passwordAlreadyEncoded=true ］`
> - Digest 認証は通信路を暗号化しない。**HTTPS 必須**。
> - realm を変更すると HA1 が全て無効になる。realm: `🔴［重要: 例 fcm-admin ］`
> - ✅ Spring Security **7.2.0** で `DigestAuthenticationFilter` / `DigestAuthenticationEntryPoint` は **非推奨ではない**（@Deprecated なし）。ただしアルゴリズムは **MD5 のみ**（RFC 7616 の SHA-256 は非対応）。

### 2.1 Spring Security 設定（✅ 実装済）

実装: [`fcm-test/app/src/main/java/com/example/fcmtest/config/SecurityConfig.java`](../../fcm-test/app/src/main/java/com/example/fcmtest/config/SecurityConfig.java)

- `@Order(1)` 管理チェーン: `securityMatcher("/admin/**", "/admin")` + `DigestAuthenticationFilter`（`setPasswordAlreadyEncoded(true)`、HA1 保存）+ CSRF 有効
- `@Order(2)` その他: `denyAll`（`/error` のみ許可。拒否すると 401 応答が 403 に化ける ✅実測）
- 管理者は `ADMIN_USERS_FILE`（`user:realm:HA1` 形式、1 行 1 ユーザ）から読込。realm 不一致の行があると **起動失敗** にする
- 設定値: `ADMIN_DIGEST_REALM`（既定 `fcm-admin`）、`ADMIN_DIGEST_KEY`（nonce 署名キー、必須）、nonce 有効期間 300 秒

### 2.1.1 検証結果（✅ 2026-12-10、Spring Boot 4.2.0 / Security 7.2.0）

| ケース | 結果 |
|---|---|
| `/`, `/api/ping`, `/firebase-messaging-sw.js`（アプリ直） | 403（アプリは /admin 専用） |
| `/admin/api/ping` 認証なし | 401 + `WWW-Authenticate: Digest realm="fcm-admin", qop="auth", nonce=...` |
| `/admin` 認証なし | 401 |
| 正しい Digest（curl `--digest`） | 200 |
| パスワード誤り | 401 |
| Basic 認証で送信 | 401（Digest のみ受付） |
| `/ADMIN/api/ping`（大文字） | 403（迂回不可） |
| `/api/../admin/api/ping` | 400（迂回不可） |
| Caddy 経由 `/admin` 認証なし / Digest / `/adminx` | 401 / 200 / 404（静的側） |

自動テスト: `fcm-test/app/src/test/java/com/example/fcmtest/DigestAuthTest.java`（5 件、`mvn test`）

> [!CAUTION]
> 🔴 **重要（リバースプロキシ配下）**
> - Digest の `uri` はクライアントが送ったパスで計算される。プロキシでパスを書き換える（例: `/mgmt` → `/admin`）と **認証が必ず失敗** する。パスは書き換えない: `🔴［重要: 例 Caddy は reverse_proxy のみ、rewrite しない ］`
> - 管理パス名を変える場合はアプリ側の `securityMatcher` と画面リンクを変更する。

### 2.2 管理者アカウント

| 項目 | 値 |
|---|---|
| 管理者ユーザ名 | `🔴［重要: 例 admin ］` |
| パスワード | `🔴［重要: 16 文字以上ランダム］` → `fcm-test/scripts/gen-admin-user.sh <user> >> secrets/admin-users.txt` で HA1 を生成（✅） |
| 複数管理者 | `🟡［TBD: 例 ファイルに複数行で定義 user:realm:HA1 ］` |
| ロックアウト | `🟡［TBD: 例 IP 毎 5 回失敗で 10 分ブロック ］` |

## 3. 機能一覧

| No | 画面 / 機能 | パス | 内容 |
|---|---|---|---|
| A1 | ダッシュボード | `/admin` | チャネル毎の購読数、直近送信結果 |
| A2 | チャネル一覧・登録・編集・削除 | `/admin/channels` | Firestore `config/channels` の `items` と `ids` を同時更新。ID は `[a-zA-Z0-9-_.~%]+` |
| A3 | 購読者一覧 | `/admin/subscriptions` | Firestore `subscribers`: 匿名 uid・トークン（先頭/末尾のみ表示）・チャネル・登録日時・最終更新・UA |
| A4 | 購読削除 | `/admin/subscriptions/{uid}` | ドキュメント削除（利用者画面は次回表示で未購読になる ✅E2E 確認） |
| A5 | 通知送信 | `/admin/send` | チャネル宛 / 個別購読者宛。方式 B（トークン一括 500 件ずつ、既定）/ A（トピック）。タイトル・本文・URL |
| A6 | 送信履歴 | `/admin/history` | Firestore `sendJobs`: 送信日時・宛先・成功数・失敗数・失敗理由 |
| A7 | メンテナンス | `/admin/maintenance` | 送信失敗（`UNREGISTERED` 等）購読者の削除、方式 A のトピック同期 |

> [!WARNING]
> 🟡 **あとで設計**
> - A5 で予約送信を持つか: `🟡［TBD: 例 持たない ］`
> - A3 の検索条件・ページング件数: `🟡［TBD: 例 チャネル・登録日で絞込、50 件/頁 ］`
> - 監査ログ（誰が何をしたか）: `🟡［TBD: 例 admin_audit テーブルに記録 ］`

> [!CAUTION]
> 🔴 **重要**
> - FCM トークンは個人の端末宛先。画面表示・ログ出力ではマスクする（例: `abcd…1234`）。
> - 送信ボタンは二重送信防止（POST 後リダイレクト + ボタン無効化）。
> - チャネル削除時: `ids` から外すと、そのチャネルを含む購読者の次回更新が Firestore ルールで拒否される。`🔴［重要: 例 削除前に全 subscribers から arrayRemove する ］`

## 4. 画面遷移

```mermaid
flowchart LR
  D["A1 ダッシュボード"] --> C["A2 チャネル"]
  D --> S["A3 購読者"]
  D --> P["A5 通知送信"]
  D --> H["A6 送信履歴"]
  D --> M["A7 メンテナンス"]
  S --> SD["A4 購読削除"]
  C --> P
  P --> H
```

## 5. 非機能

| 項目 | 方針 |
|---|---|
| 通信 | HTTPS のみ |
| アクセス元制限 | `🟡［TBD: 例 Caddy で /admin を特定 IP のみ許可 ］` |
| セッション | Digest はリクエスト毎認証。ログアウトはブラウザ依存のため「ブラウザを閉じる」と案内 |
| ログ | 認証失敗を WARN 出力（ユーザ名・IP） |
