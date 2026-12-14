# 01 利用者向け WebPush 購読サイト設計（静的コンテンツのみ）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

実装: [`fcm-test/public-site/`](../../fcm-test/public-site/)

## 1. 概要

- 認証なしで誰でもアクセスできる **静的ページ**。自前の API サーバは持たない。
- ブラウザごとに:
  - 複数チャネルそれぞれの購読 **登録** / **解除**
  - 各チャネルを **自分が購読中か** 表示
  - 通知許可状態（`Notification.permission`）の表示
- ブラウザの識別は **Firebase 匿名認証の uid**、購読状態は **Firestore `subscribers/{uid}`**。

## 2. 用語

| 用語 | 意味 |
|---|---|
| 匿名 uid | Firebase 匿名認証でブラウザごとに発行される ID。IndexedDB に保持され再訪時も同じ |
| FCM トークン | ブラウザ（Service Worker 登録）単位の宛先 ID |
| チャネル | 通知の種類。Firestore `config/channels` で管理（管理サイトで編集） |
| 購読 | `subscribers/{uid}.channels` に含まれるチャネル |

## 3. 画面

> [!NOTE]
> 利用者向けの画面構成・文言・状態ごとの案内は [04-subscribe-screen-user.md](04-subscribe-screen-user.md) で置き換える。下の図と表は今の実装（検証用）のもの。

```
┌───────────────────────────────────────────────┐
│ Web プッシュ購読テスト                         │
│ 通知の許可: 許可済み / 未許可 [許可する] / ブロック中 │
│ この端末: 登録済み（トークン abc123…wxyz）       │
│ （メッセージ欄）                                │
│ ┌ チャネル ────────────┬ 状態 ────┬ 操作 ──┐ │
│ │ お知らせ             │ ● 購読中  │ [解除] │ │
│ │ 障害情報             │ ○ 未購読  │ [登録] │ │
│ │ キャンペーン         │ ○ 未購読  │ [登録] │ │
│ └──────────────────────┴──────────┴────────┘ │
│ [すべて解除]                                    │
│ 最終受信（この画面を開いている間）: …            │
└───────────────────────────────────────────────┘
```

| 条件 | 表示 |
|---|---|
| 非対応ブラウザ（SW / PushManager / `isSupported()` が偽） | 「Web プッシュに対応していません」、登録不可 |
| `denied` | 「ブロック中」、登録ボタン無効 |
| `default` | 「未許可」＋[許可する]。登録押下時にも許可を求める |
| 購読あり / なし | ● 購読中 [解除] / ○ 未購読 [登録] |

> [!CAUTION]
> 🔴 **重要** — 「購読中か」は **Firestore（サーバ側）の状態を正** とする。管理サイトで削除された場合も再表示で未購読になる（✅ E2E で確認）。

> [!WARNING]
> 🟡 **あとで設計**
> - 自分宛のテスト通知ボタン: **静的構成では提供しない**（送信にはサーバ資格情報が必要）。管理サイトから個別送信する。
> - デザイン・文言: `🟡［TBD］`

## 4. 処理フロー

### 4.1 初期表示

```mermaid
sequenceDiagram
  participant P as ページ (app.js)
  participant SW as Service Worker
  participant A as Firebase Auth
  participant F as Firestore
  participant M as FCM
  P->>SW: register('/firebase-messaging-sw.js')
  P->>A: signInAnonymously()（既存 uid を再利用）
  A-->>P: uid
  P->>F: get config/channels
  P->>F: get subscribers/{uid}
  alt 購読あり & 通知許可済み
    P->>M: getToken({vapidKey, serviceWorkerRegistration})
    P->>F: トークンが変わっていれば update
  end
  P->>P: 描画
```

### 4.2 登録

1. `Notification.permission` が `default` なら `requestPermission()`（ボタン押下起点）
2. 許可されなければ中止（メッセージ表示）
3. `getToken()` でトークン取得
4. ドキュメントなし → `setDoc`（`token, channels:[id], userAgent, createdAt, updatedAt`）
   ドキュメントあり → `updateDoc`（`token, channels: arrayUnion(id), updatedAt`）
5. Firestore を再読込して描画

### 4.3 解除

- 個別: `updateDoc(channels: arrayRemove(id))`
- すべて: `deleteDoc` + `deleteToken()`

### 4.4 その他

- 処理中は全ボタンを無効化（二重押下防止）。
- 前面表示中の受信は SDK が通知を出さないため `onMessage` で自前表示し、「最終受信」を更新。

## 5. Service Worker

- `/firebase-messaging-sw.js`（スコープ `/`）。`importScripts('/firebase-config.js')` で設定を共有（二重管理しない）。
- `notification` ペイロード付きは SDK が自動表示。`data` のみ（`title/body/url`）は `onBackgroundMessage` で表示し、クリックで `url` を開く。

> [!NOTE]
> 🔵 **要検証** — 実 FCM で `notification` ペイロードと `onBackgroundMessage` の二重表示が起きないこと。

## 6. ファンアウト（送信は管理サイト）

静的サイトはトピック登録できないため、送信時に管理サイトがファンアウトする。

| | B. トークン一括（**既定**） | A. トピック（任意） |
|---|---|---|
| 宛先収集 | `subscribers where channels array-contains {id}` | 管理サイトが定期的に `subscribeToTopic` で同期 |
| 送信 | `sendEachForMulticast()` を **500 件ずつ** | `send(topic "ch_{id}")` 1 回 |
| 端末ごとの成否 | ✅（無効トークンを掃除できる） | ❌ |
| 静的サイトとの整合 | 常に一致 | 同期までずれる |

> [!NOTE]
> ✅ **検証済（Firebase Admin SDK for Java 9.12.0 ソース）**
> - `sendEach` / `sendEachForMulticast`: 最大 **500** 件。`sendMulticast` / `sendAll` は **@Deprecated**
> - `subscribeToTopic` / `unsubscribeFromTopic`: 最大 **1000** トークン
> - トピック名: `[a-zA-Z0-9-_.~%]+` → チャネル ID もこの文字種に限定

> [!WARNING]
> 🟡 **あとで設計** — 方式 A を使う場合の同期方法: `🟡［TBD: 例 管理サイトの「トピック同期」ボタン / Cloud Functions の Firestore トリガー（ただしサーバレスのバックエンドが増える）］`

## 7. ビルド・配備

```bash
cd fcm-test/public-site
npm ci
npm run build                         # → dist/（index.html, app.js, firebase-messaging-sw.js, style.css）
cp public/firebase-config.example.js firebase-config.js   # 値を埋める（Git 管理外）
```

- compose では Caddy が `dist/` と `firebase-config.js` をマウントして配信。
- Firebase Hosting を使う場合は `fcm-test/firebase/firebase.json` の `hosting` 設定で `firebase deploy --only hosting`（`firebase-config.js` を dist に置くこと）。

## 8. テスト（✅ 2026-12-10 実施）

```bash
npm run test:rules   # Firestore ルール（エミュレータ）20 件
npm run test:e2e     # Playwright + Auth/Firestore エミュレータ 4 シナリオ
```

| E2E シナリオ | 結果 |
|---|---|
| 通知許可あり: 3 チャネル表示 → 2 つ登録 → Firestore に保存 → 再読込で維持（同じ uid）→ 1 つ解除 → すべて解除でドキュメント削除。SW がスコープ `/` で登録 | ✅ |
| 管理側で購読を削除 → 再表示で未購読 | ✅ |
| 別ブラウザは別 uid・別購読 | ✅ |
| 通知を許可しない → 登録されない（メッセージ表示） | ✅ |

> [!CAUTION]
> 🔴 **重要（テスト環境）**
> - E2E は FCM に接続せず `testFakeToken` で偽トークンを使う。**本番の `firebase-config.js` では必ず `null`**。
> - Playwright 既定の `chrome-headless-shell` は `Notification.permission` が常に `denied`。新ヘッドレスの Chromium（`channel: 'chromium'`）を使う。

## 9. 対応ブラウザ

| ブラウザ | 対応 | 備考 |
|---|---|---|
| Chrome / Edge（PC・Android） | ○ | Chromium で E2E 済（FCM 除く） |
| Firefox | ○ | 🔵 要検証 |
| Safari（macOS） | ○ | 🔵 要検証 |
| Safari（iOS / iPadOS） | △ | ホーム画面に追加した PWA のみ（iOS 16.4 以上）。manifest 必要: `🟡［TBD: 対象にするか］`。案内文は [04](04-subscribe-screen-user.md) §5 B |

## 10. 不正利用対策

> [!CAUTION]
> 🔴 **重要** — 自前 API がないため **Firestore ルールが唯一の防御**。
> - ✅ 本人のドキュメントのみ読書き、一覧取得不可、未定義フィールド不可、存在しないチャネル不可、トークン長 1〜4096、`createdAt`/`updatedAt` はサーバ時刻のみ。
> - 匿名アカウントの大量作成・書込み連打は防げない: `🔴［重要: 例 App Check 有効化 + Firestore の使用量アラート ］`
> - 古い匿名ユーザ・無効トークンの掃除: `🟡［TBD: 例 管理サイトのメンテナンス機能で送信失敗トークンを削除 ］`
