# 13 Codespaces で実送信を検証する

本番サーバーに置く前に、Codespaces で実際に通知が届くことを確かめる。
本番の受信者に届かないよう、検証用トピック `notify-test` を使う（[12-secrets-config.md](12-secrets-config.md) で `FCM_TOPIC` に設定済み）。

## 1. Codespace を作る

1. GitHub で `ryu-karura/testsite` を開き、ブランチ `feature/fcm-notify-backends` を選ぶ。
2. Code → Codespaces → ︙ →「New with options」を選ぶ。
3. Dev container configuration で **fcm-notify** を選ぶ。
4. 本番で使う予定のバックエンドを選ぶため、事前に secret `BACKEND` を `php` か `python` にしておく（未設定なら python）。
5. 起動が終わると、ポート 8090 が Public になり、ターミナルに「受信ページ（利用者用）」と「管理画面（管理者用）」の 2 つの URL が表示される。管理画面は受信ページの URL の後ろに `/admin/` を付けたもの。

## 2. 起動ログで FCM が有効か確認する

ターミナルで実行する。

```bash
echo "SA=${FCM_SERVICE_ACCOUNT_JSON:+set} WEB=${FIREBASE_WEB_CONFIG:+set} VAPID=${FCM_VAPID_KEY:+set} TOPIC=$FCM_TOPIC"
```

- 4 つとも値があること（`set` と `notify-test`）。
- 欠けていれば、その secret の対象リポジトリを確認し、Codespace を作り直す。

## 3. 管理画面で状態を確認する

1. 表示された「管理画面（管理者用）」の URL を開き、メールの OTP でログインする。
2. 管理画面の上部の状態表示が「FCM: 送信有効 / トピック: notify-test / バックエンド: …」になっていること。
   - 「MOCK（送信せず履歴のみ）」と出る場合は、サービスアカウント鍵が渡っていない。手順 2 に戻る。

## 4. 受信ページで購読する

1. 別のタブで、表示された「受信ページ（利用者用）」の URL を開く。管理画面へのリンクや「管理」の文字が出ないことも確認する。
2. 「通知を受け取る」を押し、ブラウザの通知許可で「許可」を選ぶ。
3. 「登録しました。」と表示されること。

エラーが出た場合:

| 表示 | 原因と対処 |
|---|---|
| 現在、通知の受付を停止しています | 3 つの値のどれかが未設定。手順 2 に戻る |
| `messaging/permission-blocked` | ブラウザで通知がブロックされている。アドレスバーのサイト設定から通知を「許可」にする |
| `messaging/token-subscribe-failed` など | VAPID 鍵か Web アプリ設定が違うプロジェクトのもの。[11-firebase-setup.md](11-firebase-setup.md) の 5 を確認 |
| 登録できませんでした（`SENDER_ID_MISMATCH`） | サービスアカウント鍵と Web アプリ設定のプロジェクトが違う |
| 登録できませんでした（`PERMISSION_DENIED` など） | サービスアカウントの権限不足、または FCM API (V1) が無効 |

## 5. 通知が届くか確認する

ブラウザごとに、次の 2 つの状態で確認する。

| 状態 | 操作 | 期待する結果 |
|---|---|---|
| フォアグラウンド | 受信ページを開いたまま、管理画面から配信 | 受信ページに「受信: タイトル」と表示される |
| バックグラウンド | 受信ページのタブを閉じ、管理画面から配信 | OS の通知としてタイトルと本文が出る |

- 配信履歴の 1 件に、FCM のメッセージ ID（`projects/.../messages/...`）が表示されること。
- 確認するブラウザ: Chrome と、Edge か Firefox のどちらか。
- 届かない場合は、OS 側の通知設定（Windows の「通知」、macOS の「通知」でブラウザが許可されているか）も確認する。

## 6. 記録する

確認した結果を次の形で残す（README か、この手順書の末尾）。

```
- 日付: 2026-12-xx
- バックエンド: php / python
- Chrome: フォアグラウンド ○ / バックグラウンド ○
- Edge または Firefox: フォアグラウンド ○ / バックグラウンド ○
- 備考:
```

## 7. 後片付け

- Codespace は使い終わったら停止か削除する（無料枠を消費するため）。
- 検証で購読したブラウザは `notify-test` トピックに残るが、本番トピック `notify` には届かない。不要なら、ブラウザのサイト設定で通知の許可を取り消す。
- Firebase の API キーに Codespaces のドメインを許可していた場合（[11-firebase-setup.md](11-firebase-setup.md) の 6）、本番後に外してよい。

## 完了の確認

- [ ] 状態表示が「FCM: 送信有効 / トピック: notify-test」
- [ ] 2 種類のブラウザで、フォアグラウンド・バックグラウンドとも届いた
- [ ] 本番で使うバックエンドで確認した
- [ ] 結果を記録した

次は [14-deploy-sakura.md](14-deploy-sakura.md)。
