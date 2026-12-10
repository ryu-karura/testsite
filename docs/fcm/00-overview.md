# FCM WebPush 検証 — 全体概要

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 目的

- Firebase Cloud Messaging（FCM）による **Web プッシュ** を検証する。
- **公開サイト**（認証なし）: 誰でもアクセスでき、以下ができる。
  - 購読の **登録**
  - 購読の **削除（解除）**
  - 画面上で **自分が購読中かどうか** がわかる
  - 上記を **複数**（複数チャネル）に対して行える
- **管理サイト**（別 URL パス、**Digest 認証** 付き）: 購読者・チャネルの管理、テスト通知送信。
- ストレージ検証とは独立した別サブプロジェクト `fcm-test/` とする。

> [!WARNING]
> 🟡 **あとで設計** — 「複数」の解釈: `🟡［TBD: 例 チャネル（お知らせ / 障害 / キャンペーン 等）を複数持ち、チャネル毎に購読登録・解除・状態表示 ］`
> 別解釈: 複数の独立した購読サイトを並べる（`/site-a`, `/site-b`）。決まったら本節と [01](01-webpush-subscribe-site.md) を更新。

## 2. 構成図

```mermaid
flowchart LR
  B["ブラウザ<br/>(公開ページ + Service Worker)"]
  A["管理者ブラウザ"]
  subgraph docker["docker network: fcm-net"]
    RP["reverse-proxy<br/>(TLS 終端)"]
    APP["fcm-app<br/>Spring Boot<br/>/ 公開, /api 公開API, /admin 管理"]
    DB[("db<br/>PostgreSQL")]
  end
  FCM["Firebase Cloud Messaging"]
  B -- HTTPS --> RP --> APP
  A -- "HTTPS + Digest認証 /admin" --> RP
  APP --> DB
  APP -- "Admin SDK (HTTP v1)" --> FCM
  FCM -- "Push" --> B
  B -- "getToken (VAPID)" --> FCM
```

## 3. URL パス設計

| パス | 用途 | 認証 |
|---|---|---|
| `/` | 公開購読ページ | なし |
| `/firebase-messaging-sw.js` | Service Worker（**ルート配置**） | なし |
| `/api/**` | 公開 API（購読登録・解除・状態取得） | なし（レート制限あり） |
| `/admin/**` | 管理サイト | **Digest 認証** |
| `/admin/api/**` | 管理 API | **Digest 認証** |

> [!CAUTION]
> 🔴 **重要** — 管理パス名: `🔴［重要: 例 /admin → 推測されにくい名前 /mgmt-xxxx に変更検討 ］`
> Digest 認証の対象範囲が `/admin` 配下 **すべて**（静的ファイル・API 含む）であることを確認する。

## 4. 前提条件

> [!CAUTION]
> 🔴 **重要**
> - Web Push / Service Worker は **HTTPS 必須**（`localhost` のみ例外）。公開には正規の TLS 証明書が要る。
> - Firebase プロジェクトのサービスアカウント鍵（JSON）は **秘密情報**。Git 管理外・コンテナへは secret / read-only マウント。
> - VAPID 公開鍵はフロントに埋め込む（公開して良い）。秘密鍵は Firebase 側管理。

| 項目 | 値 |
|---|---|
| Firebase プロジェクト ID | `🟡［TBD: 例 testsite-fcm-xxxx ］` |
| Web アプリ設定（apiKey 等） | `🟡［TBD: Firebase Console → プロジェクト設定 → マイアプリ ］` |
| VAPID 公開鍵 | `🟡［TBD: Firebase Console → Cloud Messaging → Web Push 証明書 ］` |
| サービスアカウント鍵 | `🔴［重要: 例 ./secrets/firebase-sa.json（Git 管理外）］` |
| 公開ドメイン | `🟡［TBD: 例 push.example.com ］` |
| 公開手段 | `🟡［TBD: 例 Cloudflare Tunnel / ngrok / VPS + Let's Encrypt ］` |

## 5. 技術スタック

| 項目 | 採用案 |
|---|---|
| バックエンド | Java 21 + Spring Boot **4.2.0**（Spring Security 7.2.0）✅ 骨格実装・Digest 認証テスト済 |
| FCM 送信 | Firebase Admin SDK for Java **9.12.0**（上限値はソースで確認済。[03](03-api-and-data.md) 参照） |
| 認証（管理） | Spring Security `DigestAuthenticationFilter`（詳細は [02](02-admin-site.md)） |
| DB | PostgreSQL `🟡［TBD: 例 16。軽量化するなら H2 file モード ］` |
| フロント（公開） | 素の HTML + JS（Firebase JS SDK modular） |
| フロント（管理） | Thymeleaf `🟡［TBD: 例 SPA にしない ］` |
| リバースプロキシ | Caddy（TLS・Let's Encrypt 自動化） |

## 6. ディレクトリ構成（予定）

```
fcm-test/
├── compose.yaml
├── .env.example
├── secrets/                # firebase-sa.json, admin-users.txt（Git 管理外）
├── scripts/gen-admin-user.sh  # ✅ Digest 用 HA1 生成
├── proxy/Caddyfile
└── app/
    ├── Dockerfile
    ├── pom.xml               # ✅ Maven（Spring Boot 4.2.0）
    └── src/main/
        ├── java/com/example/fcmtest/...
        └── resources/
            ├── static/index.html, app.js, firebase-messaging-sw.js
            └── templates/admin/*.html
```

## 7. 検証状況（2026-12-10）

| 項目 | 状態 |
|---|---|
| `/admin` Digest 認証（Spring Security 7.2.0） | ✅ 実起動 + curl `--digest` + 自動テスト 5 件 |
| Firebase Admin SDK の送信上限・トピック名規則 | ✅ SDK ソースで確認 |
| 実際のプッシュ送受信・ブラウザ購読 | 🔵 **未検証**: Firebase プロジェクト（サービスアカウント鍵・VAPID 鍵）と HTTPS 公開ドメインが必要。この検証環境からは Firebase に到達不可 |

実装済みの骨格: [`fcm-test/app/`](../../fcm-test/app/)（SecurityConfig・疎通用エンドポイント・Digest テスト）、[`fcm-test/scripts/gen-admin-user.sh`](../../fcm-test/scripts/gen-admin-user.sh)

## 8. 設計書

- [01 公開 WebPush 購読サイト設計](01-webpush-subscribe-site.md)
- [02 管理サイト設計（Digest 認証）](02-admin-site.md)
- [03 API・データ設計](03-api-and-data.md)
