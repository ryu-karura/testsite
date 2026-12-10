# 01 公開 WebPush 購読サイト設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 概要

認証なしで誰でもアクセスできる公開ページ。ブラウザ単位で以下を行う。

- 複数チャネルそれぞれについて購読 **登録** / **解除**
- 各チャネルについて **自分（このブラウザ）が購読中か** を表示
- 通知許可状態（`Notification.permission`）の表示

## 2. 用語

| 用語 | 意味 |
|---|---|
| FCM トークン | ブラウザ（Service Worker 登録）単位で発行される宛先 ID |
| チャネル | 通知の種類。サーバ側マスタで管理（管理サイトで CRUD） |
| 購読 | 「トークン × チャネル」の組 |
| クライアント ID | ブラウザを識別するランダム UUID（localStorage 保存）。トークン更新時の紐付け用 |

## 3. 画面設計

### 3.1 レイアウト（ワイヤーフレーム）

```
┌───────────────────────────────────────────────┐
│ Web プッシュ購読テスト                         │
│                                               │
│ 通知の許可: [許可済み ✅] / [未許可 ⚠ 許可する] │
│ この端末の状態: トークン取得済み (abcd…1234)    │
│                                               │
│ ┌ チャネル ────────────┬ 状態 ────┬ 操作 ──┐ │
│ │ お知らせ             │ ● 購読中  │ [解除] │ │
│ │ 障害情報             │ ○ 未購読  │ [登録] │ │
│ │ キャンペーン         │ ○ 未購読  │ [登録] │ │
│ └──────────────────────┴──────────┴────────┘ │
│                                               │
│ [すべて解除]  [テスト通知を自分に送る]          │
│ 最終受信: 2026-12-10 12:34 「タイトル」         │
└───────────────────────────────────────────────┘
```

> [!WARNING]
> 🟡 **あとで設計**
> - チャネル一覧の初期値: `🟡［TBD: 例 news（お知らせ）, incident（障害情報）, campaign（キャンペーン）］`
> - 「テスト通知を自分に送る」ボタンを公開側に置くか: `🟡［TBD: 例 置く。ただしレート制限 1 回/分/クライアント ］`
> - デザイン（CSS フレームワーク）: `🟡［TBD: 例 なし / Pico.css ］`

### 3.2 状態表示ルール

| 条件 | 表示 |
|---|---|
| ブラウザ非対応（`!('serviceWorker' in navigator) \|\| !('PushManager' in window)`） | 「このブラウザは非対応」・操作不可 |
| `Notification.permission === 'denied'` | 「通知がブロックされています。ブラウザ設定から許可してください」・登録ボタン無効 |
| `default` | 「登録時に許可を求めます」 |
| `granted` かつ トークンあり | チャネル毎に購読状態を表示 |
| サーバ上の購読あり | ● 購読中 / [解除] |
| サーバ上の購読なし | ○ 未購読 / [登録] |

> [!CAUTION]
> 🔴 **重要** — 「購読中か」の判定は **サーバに問い合わせた結果** を正とする（localStorage だけで判定しない）。
> 管理サイトで削除された場合や、トークンが無効化された場合に表示がずれるため。

## 4. 処理フロー

### 4.1 初期表示

```mermaid
sequenceDiagram
  participant P as ページ
  participant SW as Service Worker
  participant F as FCM
  participant S as サーバ
  P->>S: GET /api/channels
  P->>SW: navigator.serviceWorker.register('/firebase-messaging-sw.js')
  alt permission == granted
    P->>F: getToken({vapidKey, serviceWorkerRegistration})
    F-->>P: token
    P->>S: POST /api/clients/sync {clientId, token}
    P->>S: GET /api/subscriptions?clientId=...
    S-->>P: [購読中チャネル]
  end
  P->>P: 一覧描画
```

### 4.2 登録

1. `Notification.requestPermission()`（未許可時のみ・**ユーザ操作起点**で呼ぶ）
2. `getToken()` でトークン取得
3. `POST /api/subscriptions` `{clientId, token, channelId}`
4. サーバ: DB 登録 + `🟡［TBD: 例 FCM トピック "ch_{channelId}" へ subscribeToTopic ］`
5. 応答後、該当行を「購読中」に更新

### 4.3 解除

1. `DELETE /api/subscriptions/{channelId}?clientId=...`
2. サーバ: DB 削除 + `unsubscribeFromTopic`
3. 全チャネル解除時に `deleteToken()` も呼ぶか: `🟡［TBD: 例 「すべて解除」時のみ deleteToken ］`

### 4.4 トークン更新

- ページ表示毎に `getToken()` し、前回値（localStorage）と異なれば `/api/clients/sync` で差し替え。
- サーバは clientId に紐づく購読のトークンを更新し、トピック購読もやり直す。

> [!CAUTION]
> 🔴 **重要** — 送信方式の選択: `🔴［重要: 例 A. FCM トピック送信 / B. DB からトークン列挙して個別送信 ］`
> - A: 送信が簡単・大量向き。ただし「誰に届いたか」を個別に追えない。
> - B: 送信結果（無効トークン）を検知して DB から掃除できる。検証用途には B が向く。
> 決定により API・データ設計（[03](03-api-and-data.md)）が変わる。

## 5. Service Worker

- 配置: **`/firebase-messaging-sw.js`（ルート）**。スコープを `/` にするため。
- 役割:
  - バックグラウンド受信時の通知表示（`onBackgroundMessage`）
  - 通知クリックで `🟡［TBD: 例 data.url を開く。無ければ / ］`

> [!CAUTION]
> 🔴 **重要**
> - Service Worker はキャッシュされやすい。`Cache-Control: no-cache` を返すようにプロキシ/サーバを設定する。
> - Firebase 設定（apiKey 等）を SW 内にも記述する必要がある。値の二重管理を避ける方法: `🟡［TBD: 例 /firebase-config.js を importScripts ］`

## 6. メッセージ形式（案）

```json
{
  "notification": { "title": "🟡TBD タイトル", "body": "🟡TBD 本文" },
  "data": {
    "channelId": "news",
    "url": "/",
    "sentAt": "2026-12-10T12:34:56Z",
    "messageId": "🟡TBD UUID"
  },
  "webpush": {
    "fcmOptions": { "link": "🟡［TBD: 例 https://push.example.com/ ］" }
  }
}
```

> [!NOTE]
> 🔵 **要検証** — `notification` ペイロードを含めると SDK が自動表示し、`onBackgroundMessage` と二重表示になる場合がある: `🔵［要検証: data のみ送る方式との比較］`

## 7. 対応ブラウザ

| ブラウザ | 対応 | 備考 |
|---|---|---|
| Chrome / Edge（PC・Android） | ○ | |
| Firefox | ○ | |
| Safari（macOS） | ○ | `🔵［要検証］` |
| Safari（iOS / iPadOS） | △ | ホーム画面に追加した PWA のみ。manifest が必要: `🟡［TBD: 対象にするか］` |

## 8. 不正利用対策（公開ページ）

> [!CAUTION]
> 🔴 **重要** — 公開 API は認証がないため以下を必須とする。
> - レート制限: `🔴［重要: 例 IP 毎 30 req/分、clientId 毎 10 req/分 ］`
> - clientId は UUID v4 形式チェック。チャネル ID はマスタ存在チェック。
> - 他人の clientId を指定した解除を防ぐ手段: `🟡［TBD: 例 clientId と token の組一致を必須にする ］`
> - CORS: 同一オリジンのみ許可。
