# 12 設定値の登録

[11-firebase-setup.md](11-firebase-setup.md) で用意した 3 つの値を、アプリに渡す。
渡し方は動かす場所で異なる。

| 動かす場所 | 渡し方 |
|---|---|
| GitHub Codespaces（検証） | Codespaces secrets |
| 手元の Docker | `fcm-notify/.env`（Git の管理外） |
| さくらのレンタルサーバー（本番） | `app/config.ini` と、鍵ファイル |

3 つがそろうと、管理画面の状態表示が「FCM: 送信有効」になり、受信ページ（`/subscribe.html`）が使えるようになる。
サービスアカウント鍵だけなら送信はできるが、受信ページは無効のまま。

## A. Codespaces secrets（検証用）

GitHub CLI で登録する。値は画面に出ず、会話やファイルにも残らない。

```bash
# サービスアカウント鍵（ファイルから 1 行の JSON にして渡す）
jq -c . ~/秘密の場所/service-account.json | gh secret set FCM_SERVICE_ACCOUNT_JSON --user --repos ryu-karura/testsite

# Web アプリ設定
jq -c . ~/秘密の場所/firebase-web-config.json | gh secret set FIREBASE_WEB_CONFIG --user --repos ryu-karura/testsite

# VAPID 公開鍵（実行すると入力を求められるので貼り付ける）
gh secret set FCM_VAPID_KEY --user --repos ryu-karura/testsite

# 検証の間は本番と別のトピックを使う
gh secret set FCM_TOPIC --user --repos ryu-karura/testsite --body notify-test
```

- `jq` がない場合は、ブラウザの GitHub → Settings → Codespaces → Secrets から登録してもよい。値は JSON ファイルの中身をそのまま貼る。
- 登録したら名前を確認する（値は表示されない）。

  ```bash
  gh api user/codespaces/secrets --jq '.secrets[].name'
  ```

- secrets は Codespace の**起動時**に読み込まれる。登録後に既存の Codespace を使う場合は、停止して起動し直す。

## B. 手元の Docker（任意）

`fcm-notify/.env` に書く。`.env` は Git の管理外。

```ini
FCM_TOPIC=notify-test
FCM_SERVICE_ACCOUNT_JSON={"type":"service_account",...}   # 1 行の JSON
FIREBASE_WEB_CONFIG={"apiKey":"...",...}
FCM_VAPID_KEY=B...
```

`jq -c . service-account.json` の出力を貼ると 1 行になる。
手元の Docker は `http://localhost` で動くため、ブラウザの通知も localhost に限り試せる。

## C. さくらのレンタルサーバー（本番）

JSON は `config.ini` に直接書かず、ファイルとして `app/` に置き、そのパスを `config.ini` に書く。

| 置くもの | サーバーの置き場所 | パーミッション |
|---|---|---|
| `service-account.json` | `/home/<アカウント名>/fcm-notify/app/service-account.json` | `600` |
| `firebase-web-config.json` | `/home/<アカウント名>/fcm-notify/app/firebase-web-config.json` | `600` |
| `config.ini` | `/home/<アカウント名>/fcm-notify/app/config.ini` | `600` |

`config.ini` に書く行（パスは**絶対パス**）:

```ini
FCM_TOPIC="notify"
FCM_SERVICE_ACCOUNT_JSON_FILE="/home/<アカウント名>/fcm-notify/app/service-account.json"
FIREBASE_WEB_CONFIG_FILE="/home/<アカウント名>/fcm-notify/app/firebase-web-config.json"
FCM_VAPID_KEY="B..."
```

- さくらのレンタルサーバーは CGI を自分のユーザー権限で動かすため、`600`（自分だけ読める）でもアプリから読める。
- アップロードとパーミッションの変え方は [14-deploy-sakura.md](14-deploy-sakura.md) の 5（アップロード）と 7（FCM を有効にする）。設定と鍵は Git の外の `<秘密フォルダ>` にまとめておく（同じ手順書の 4-2）。

## 鍵の保管

- 手元に残すサービスアカウント鍵は 1 つだけにし、パスワードマネージャーや暗号化した場所に置く。
- 「ダウンロード」フォルダに残ったファイルは、登録が終わったら消す。
- 鍵が漏れた疑いがあるときの対応は [15-operations.md](15-operations.md) の「鍵の漏えい」。

## 完了の確認

- [ ] Codespaces secrets に 4 つ（`FCM_SERVICE_ACCOUNT_JSON`・`FIREBASE_WEB_CONFIG`・`FCM_VAPID_KEY`・`FCM_TOPIC`）がある
- [ ] 4 つとも対象リポジトリに `ryu-karura/testsite` が入っている
- [ ] 鍵ファイルがリポジトリの中にない（`git status` に出てこない）

次は [13-verify-codespaces.md](13-verify-codespaces.md)。
