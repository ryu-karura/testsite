# 03 データ設計（Firestore）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

利用者向けサイトは静的のため **公開 API はない**。データはすべて Cloud Firestore に置き、
利用者はセキュリティルールの範囲で直接読み書き、管理サイトは Admin SDK（ルール対象外）で読み書きする。

## 1. コレクション

| パス | 内容 | 利用者（ルール） | 管理サイト |
|---|---|---|---|
| `config/channels` | チャネル一覧 | 読取のみ | 読書き |
| `subscribers/{uid}` | ブラウザ（匿名 uid）ごとの購読 | **本人のみ** get / create / update / delete。list 不可 | 読書き・検索 |
| `sendJobs/{jobId}` | 送信履歴 | 不可 | 読書き |
| `sendJobs/{jobId}/results/{n}` | 宛先ごとの結果 | 不可 | 読書き |
| その他 | — | 不可 | — |

### 1.1 `config/channels`

```json
{
  "ids": ["news", "incident", "campaign"],
  "items": [
    { "id": "news", "name": "お知らせ", "description": "一般のお知らせ" },
    { "id": "incident", "name": "障害情報", "description": "障害・メンテナンス" },
    { "id": "campaign", "name": "キャンペーン", "description": "" }
  ]
}
```

- `ids` はルールでの存在チェック用（`channels.hasOnly(ids)`）。**`items` と必ず一致** させる（管理サイトで同時更新）。
- チャネル ID は `[a-zA-Z0-9-_.~%]+`（FCM トピック名と同じ制約）。
- チャネル削除時: `ids` から外すと、そのチャネルを含む購読者は **次の更新時にルールで拒否** される。
  対応: `🔴［重要: 例 削除前に subscribers から arrayRemove する / 無効化フラグで残す ］`

### 1.2 `subscribers/{uid}`

| フィールド | 型 | 制約（ルール） |
|---|---|---|
| `token` | string | 1〜4096 文字 |
| `channels` | array<string> | 最大 20、重複不可、`config/channels.ids` に含まれること |
| `userAgent` | string | 任意、最大 512 |
| `createdAt` | timestamp | 作成時 `request.time`、以後変更不可 |
| `updatedAt` | timestamp | 毎回 `request.time` |

上記以外のフィールドは不可（`keys().hasOnly`）。ルール本体: [`fcm-test/firebase/firestore.rules`](../../fcm-test/firebase/firestore.rules)（✅ 20 件のテスト済）

> [!CAUTION]
> 🔴 **重要**
> - FCM トークンは端末の宛先。**一覧取得（list）を禁止** し、他人のトークンを収集できないようにしている。
> - 管理サイトが無効トークンを検知したら **ドキュメントごと削除** する（利用者側の再表示で「未購読」になり、再登録できる）。

### 1.3 `sendJobs/{jobId}`

| フィールド | 内容 |
|---|---|
| `mode` | `tokens` / `topic` |
| `target` | `{type: "channel" \| "subscriber", id}` |
| `title`, `body`, `url` | 内容 |
| `sentBy` | 管理者名（Digest のユーザ名） |
| `sentAt` | 送信日時 |
| `successCount`, `failureCount` | 方式 B のみ |

`results/{n}`: `{ uid, status: success|failure, errorCode }`（方式 B のみ）

> [!WARNING]
> 🟡 **あとで設計**
> - 送信履歴の保持期間: `🟡［TBD: 例 90 日。Firestore TTL ポリシーで自動削除 ］`
> - 大量の results を書く費用: `🟡［TBD: 例 失敗分のみ保存 ］`

## 2. インデックス

| クエリ | インデックス |
|---|---|
| `subscribers where channels array-contains X` | 単一フィールド（自動） |
| 購読者一覧（管理画面）`orderBy updatedAt desc` | 単一フィールド（自動） |
| `channels array-contains X` + `orderBy updatedAt` | `🟡［TBD: 必要になったら firestore.indexes.json に追加］` |

## 3. 送信処理（管理サイト）

方式 B（トークン一括、既定）:

1. `subscribers where channels array-contains {channelId}` を取得
2. `sendEachForMulticast()` で **500 件ずつ** 送信（✅ 上限 500 を SDK で確認。`sendMulticast` は非推奨）
3. 結果を `sendJobs` に保存
4. `UNREGISTERED` / `INVALID_ARGUMENT` のトークンを持つ `subscribers/{uid}` を削除

方式 A（トピック、任意）:

1. 同期処理で `subscribeToTopic(tokens, "ch_{channelId}")`（✅ 1 回最大 1000）。解除分は `unsubscribeFromTopic`
2. `send(Message.topic("ch_{channelId}"))` を 1 回

> [!CAUTION]
> 🔴 **重要** — FCM Legacy API（サーバキー）は廃止済み。**HTTP v1（Admin SDK）** を使う。

## 4. 環境変数（管理サイト）

| 変数 | 例 | 区分 |
|---|---|---|
| `GOOGLE_APPLICATION_CREDENTIALS` | `/run/secrets/firebase-sa` | 🔴 |
| `ADMIN_USERS_FILE` | `/run/secrets/admin-users` | 🔴 |
| `ADMIN_DIGEST_REALM` | `fcm-admin` | 🔴 変更すると HA1 が全て無効 |
| `ADMIN_DIGEST_KEY` | `openssl rand -hex 32` | 🔴 未設定だと起動失敗 |

利用者向けサイトの設定は `public-site/firebase-config.js`（公開値のみ）。

## 5. ローカル検証（エミュレータ）

`fcm-test/firebase/firebase.json` のエミュレータ設定（プロジェクト `demo-fcm-test`、実プロジェクト不要）:

| エミュレータ | ポート |
|---|---|
| Auth | 9099 |
| Firestore | 8085 |

`firebase-config.js` の `emulators` を設定するとページがエミュレータに接続する。FCM はエミュレータがないため `testFakeToken` で代替（送受信は実プロジェクトで検証）。
