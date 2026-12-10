# FCM WebPush 検証 — 全体概要

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 目的

- Firebase Cloud Messaging（FCM）による **Web プッシュ** を検証する。
- **利用者向けサイト**（認証なし・**静的コンテンツのみ、自前バックエンドなし**）:
  - 購読の **登録** / **削除（解除）**
  - 画面上で **自分（このブラウザ）が購読中か** がわかる
  - 上記を **複数チャネル** に対して行える
- **管理サイト**（別 URL パス `/admin`、**Digest 認証**、バックエンドあり）: チャネル管理・購読者管理・通知送信。
- ストレージ検証とは独立した別サブプロジェクト `fcm-test/`。

> [!WARNING]
> 🟡 **あとで設計** — 「複数」の解釈: 現状は **チャネル（お知らせ / 障害情報 / キャンペーン 等）を複数持ち、チャネル毎に購読登録・解除・状態表示** で実装。
> 別解釈（複数の独立した購読サイト）が必要なら `🟡［TBD］`

## 2. 方針: 利用者向けは静的のみ

自前 API を持たず、ブラウザから **Firebase のマネージドサービスを直接** 使う。

| 機能 | 実現方法 |
|---|---|
| ブラウザの識別 | **Firebase 匿名認証**（ブラウザごとに uid、IndexedDB に永続化） |
| 購読状態の保存・表示 | **Cloud Firestore** `subscribers/{uid}`（本人のみ読書き可） |
| チャネル一覧 | Firestore `config/channels`（誰でも読取可、書込みは管理サイトのみ） |
| 権限制御 | **Firestore セキュリティルール**（[`fcm-test/firebase/firestore.rules`](../../fcm-test/firebase/firestore.rules)） |
| プッシュ受信 | FCM JS SDK + Service Worker |
| 配信 | 任意の静的ホスティング（本構成では Caddy。Firebase Hosting でも可） |

> [!CAUTION]
> 🔴 **重要** — 静的サイトからは **FCM トピックへの登録（subscribeToTopic）ができない**（サーバ資格情報が必要）。
> そのため購読は Firestore に記録し、**送信時に管理サイトが Firestore から宛先を集めてファンアウト** する（[01 §6](01-webpush-subscribe-site.md#6-ファンアウト送信は管理サイト)）。

## 3. 構成図

```mermaid
flowchart LR
  B["利用者ブラウザ<br/>静的ページ + Service Worker"]
  A["管理者ブラウザ"]
  subgraph docker["compose: fcm-test"]
    RP["proxy (Caddy)<br/>/ → 静的ファイル<br/>/admin → app"]
    APP["app (Spring Boot)<br/>/admin のみ・Digest 認証"]
  end
  subgraph firebase["Firebase（マネージド）"]
    AUTH["匿名認証"]
    FS[("Firestore<br/>config/channels<br/>subscribers/{uid}")]
    FCM["Cloud Messaging"]
  end
  B -- "HTML/JS 取得" --> RP
  B -- "匿名サインイン" --> AUTH
  B -- "購読の読書き（ルールで制限）" --> FS
  B -- "getToken (VAPID)" --> FCM
  A -- "HTTPS + Digest" --> RP --> APP
  APP -- "Admin SDK（ルール対象外）" --> FS
  APP -- "Admin SDK 送信" --> FCM
  FCM -- "Push" --> B
```

## 4. URL パス

| パス | 提供元 | 認証 |
|---|---|---|
| `/` `/index.html` `/app.js` `/style.css` | 静的ファイル | なし |
| `/firebase-messaging-sw.js` | 静的ファイル（**ルート配置**、`Cache-Control: no-cache`） | なし |
| `/firebase-config.js` | 静的ファイル（配備時に作成、`no-cache`） | なし |
| `/admin`, `/admin/**` | 管理アプリ | **Digest 認証** |
| 上記以外 | 静的ファイル側で 404 | — |

管理アプリ自身も `/admin` 以外は 403 を返す（プロキシ設定ミス時の保険）。✅確認済

## 5. 前提条件

> [!CAUTION]
> 🔴 **重要**
> - Web Push / Service Worker は **HTTPS 必須**（`localhost` のみ例外）。
> - Firebase Console で **匿名認証を有効化** する。
> - Firestore に **セキュリティルールを必ずデプロイ** する（`firebase deploy --only firestore:rules`）。テストモードのまま公開しない。
> - サービスアカウント鍵（JSON）は **管理サイトのみ** が使う秘密情報。静的サイトには置かない。
> - `firebase-config.js` の値（apiKey 等・VAPID 公開鍵）は公開して良い値。

| 項目 | 値 |
|---|---|
| Firebase プロジェクト ID | `🟡［TBD: 例 testsite-fcm-xxxx ］` |
| Web アプリ設定 | `🟡［TBD: Firebase Console → プロジェクト設定 → マイアプリ ］` → `public-site/firebase-config.js` |
| VAPID 公開鍵 | `🟡［TBD: Cloud Messaging → ウェブプッシュ証明書 ］` → 同上 |
| サービスアカウント鍵 | `🔴［重要: fcm-test/secrets/firebase-sa.json（Git 管理外）］` |
| 公開ドメイン | `🟡［TBD: 例 push.example.com → .env の SITE_ADDRESS ］` |
| 不正利用対策 | `🟡［TBD: 例 Firebase App Check（reCAPTCHA Enterprise）］` |

## 6. 技術スタック

| 項目 | 採用 |
|---|---|
| 利用者向け | 素の HTML + JS、Firebase JS SDK **13.5.0**（`firebase/auth`・`firebase/firestore/lite`・`firebase/messaging`）を **esbuild でバンドル**（実行時に CDN を使わない。app.js 約 250KB） |
| ルール | Firestore セキュリティルール v2 |
| 管理サイト | Java 21 + Spring Boot **4.2.0**（Spring Security 7.2.0、Digest 認証） |
| 送信・管理データ | Firebase Admin SDK for Java **9.12.0**（Firestore / FCM） |
| リバースプロキシ | Caddy 2 |
| DB | なし（**PostgreSQL は廃止**。購読・送信履歴とも Firestore） |

## 7. ディレクトリ構成

```
fcm-test/
├── compose.yaml                  # proxy(Caddy) + app
├── .env.example
├── proxy/Caddyfile
├── secrets/                      # admin-users.txt, firebase-sa.json（Git 管理外）
├── scripts/gen-admin-user.sh     # Digest 用 HA1 生成
├── firebase/                     # Firebase CLI 設定
│   ├── firebase.json             # ルール・Hosting・エミュレータ
│   ├── firestore.rules
│   └── firestore.indexes.json
├── public-site/                  # 利用者向け（静的）
│   ├── package.json              # build / test:rules / test:e2e
│   ├── scripts/build.mjs         # → dist/
│   ├── public/                   # index.html, style.css, firebase-config.example.js
│   ├── src/app.js, src/sw.js
│   └── test/rules.test.mjs, test/e2e.test.mjs
└── app/                          # 管理サイト（Spring Boot）
```

## 8. 起動（ローカル）

```bash
cd fcm-test
cp .env.example .env                                   # ADMIN_DIGEST_KEY を設定
mkdir -p secrets
scripts/gen-admin-user.sh admin >> secrets/admin-users.txt
cp /path/to/service-account.json secrets/firebase-sa.json
(cd public-site && npm ci && npm run build && cp public/firebase-config.example.js firebase-config.js)  # 値を埋める
docker compose up -d --build
# 利用者向け: http://localhost:8080/   管理: http://localhost:8080/admin
```

## 9. 検証状況（2026-12-10）

| 項目 | 状態 |
|---|---|
| Firestore ルール（本人のみ・チャネル検証・一覧禁止 等） | ✅ エミュレータで 20 件 |
| 静的ページの登録・解除・状態表示・複数チャネル・再読込・別ブラウザ・通知拒否 | ✅ Playwright + Auth/Firestore エミュレータで 4 シナリオ（FCM トークンのみ偽装） |
| Caddy 経由: `/` 静的、`/admin` Digest、`/adminx` は 404 | ✅ |
| `/admin` Digest 認証（Spring Security 7.2.0）、`/admin` 以外は 403 | ✅ 自動テスト 5 件 |
| Firebase Admin SDK の送信上限・トピック名規則 | ✅ SDK ソースで確認 |
| 実 FCM でのトークン取得・プッシュ受信 | 🔵 **未検証**（Firebase プロジェクトと HTTPS 公開ドメインが必要） |
| 管理機能（チャネル編集・送信・履歴） | 🟡 未実装（[02](02-admin-site.md)） |

## 10. 設計書

- [01 利用者向け WebPush 購読サイト設計（静的）](01-webpush-subscribe-site.md)
- [02 管理サイト設計（Digest 認証）](02-admin-site.md)
- [03 データ設計（Firestore）](03-api-and-data.md)
