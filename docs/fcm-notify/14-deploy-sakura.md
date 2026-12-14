# 14 本番サーバーへの設置（さくらのレンタルサーバー）

PHP か Python のバックエンドを、さくらのレンタルサーバーに CGI として置く。
一式の中身と置き方の基本は [fcm-notify/README.md](../../fcm-notify/README.md) の「レンタルサーバーに置く」も参照。

以下では、公開 URL を `https://example.sakura.ne.jp/notify/`、アカウント名を `<アカウント名>` として書く。

## 1. 事前準備（コントロールパネル）

1. **HTTPS を有効にする**
   - パスキーと Web Push はどちらも HTTPS が必須。
   - 初期ドメイン（`*.sakura.ne.jp`）は最初から HTTPS で使える。
   - 独自ドメインを使う場合は、ドメイン設定で無料 SSL（Let's Encrypt）を有効にし、反映を待つ。
2. **SSH を使えるようにする**
   - ファイルの設置とパーミッションの変更に使う。FTP（SFTP）だけでも設置はできるが、確認作業が楽になる。
3. **Python を使う場合は場所を確認する**
   - SSH で `which python3` と `python3 --version` を実行する。
   - 3.8 以上であること。場所が `/usr/local/bin/python3` 以外なら、`index.cgi` の 1 行目を書き換える。

## 2. 一式を作る（手元）

```bash
bash fcm-notify/scripts/package.sh php      # Python なら python
# → fcm-notify/dist/fcm-notify-php.zip
```

zip の中は `app/`（アプリ本体）と `www/`（公開する入口）の 2 つ。

## 3. アップロードと配置

| zip の中 | 置き場所 | 説明 |
|---|---|---|
| `app/` | `/home/<アカウント名>/fcm-notify/app/` | **公開ディレクトリの外**に置く |
| `www/` の中身 | `/home/<アカウント名>/www/notify/` | 公開 URL の `/notify/` になる |

SSH での例:

```bash
cd ~ && mkdir -p fcm-notify www/notify
unzip -o fcm-notify-php.zip -d fcm-notify-tmp
cp -R fcm-notify-tmp/app fcm-notify/
cp -R fcm-notify-tmp/www/. www/notify/
rm -rf fcm-notify-tmp fcm-notify-php.zip
```

- 入口ファイルは、既定では「入口の 1 つ上の `app/`」を見に行く。上の配置（`www/notify/` と `fcm-notify/app/`）では場所が合わないので、入口ファイルの該当行を絶対パスに書き換える。
  - PHP（`www/notify/index.php`）: `$appDir = '/home/<アカウント名>/fcm-notify/app';`
  - Python（`www/notify/index.cgi`）: `APP_DIR = "/home/<アカウント名>/fcm-notify/app"`
- Python の場合は `index.cgi` のパーミッションを `755` にする（`chmod 755 www/notify/index.cgi`）。

## 4. 設定ファイルを置く

1. 見本から `app/config.ini` を作る（見本: [config.sample.ini](../../fcm-notify/config.sample.ini)）。
2. 最低限、次を書く。

   ```ini
   [fcm-notify]
   APP_ORIGIN="https://example.sakura.ne.jp"
   DATA_DIR="data"
   ADMIN_PASS=""
   SMTP_URL="smtps://you%40gmail.com:アプリパスワード@smtp.gmail.com:465"
   MAIL_FROM="fcm-notify <you@gmail.com>"
   ADMIN_EMAIL="you@gmail.com"
   ```

   - `APP_ORIGIN` はパスを付けない（`/notify` は不要）。パスキーはこのホスト名に紐づくので、後からドメインを変えるとパスキーの登録し直しが必要になる。
3. 最初は **FCM の 3 項目を書かずに** MOCK で起動し、ログインまで確認する（手順 5）。
4. パーミッションを絞る。

   ```bash
   chmod 600 ~/fcm-notify/app/config.ini
   chmod 700 ~/fcm-notify/app/data 2>/dev/null || true
   ```

## 5. MOCK で動作確認

1. `https://example.sakura.ne.jp/notify/` を開くと、ログイン画面に移ること。
2. 初回は起動時の OTP メールがないので、ログイン画面の「ワンタイムパスワードを再送」を押す。
3. 届いた OTP でログインし、管理画面の「パスキーを登録」でパスキーを登録する。
4. 状態表示が「FCM: MOCK（送信せず履歴のみ）」で、配信すると履歴に残ること。
5. Web から見えてはいけないものが見えないこと（どれも 403 か 404 になる）。
   - `https://example.sakura.ne.jp/fcm-notify/app/config.ini` のような URL が存在しない（`app/` が公開ディレクトリの外にある）こと
   - `https://example.sakura.ne.jp/notify/.htaccess`

うまくいかないとき:

| 症状 | 確認すること |
|---|---|
| 500 Internal Server Error | 入口ファイルの `app/` の場所。Python: `index.cgi` の 1 行目と `755`、改行コードが LF か。詳細はエラーログ（コントロールパネルのログ） |
| POST だけ 403 になる | さくらの「WAF」が誤検知している。コントロールパネルの WAF ログを見て、`/notify/` で WAF を無効にする |
| OTP メールが届かない | `SMTP_URL` の形式。送信できなかった理由と OTP は、エラーログ（コントロールパネルのログ）に出る |
| パスキー登録で失敗 | `APP_ORIGIN` が実際の URL の origin と完全に一致しているか（`https://`、`www` の有無） |

## 6. FCM を有効にする

1. 鍵ファイルを置き、`config.ini` に FCM の項目を追記する（[12-secrets-config.md](12-secrets-config.md) の C）。
   - `FCM_TOPIC="notify"`（本番トピック）
2. 管理画面を再読み込みし、状態表示が「FCM: 送信有効 / トピック: notify」になること。
3. 自分のブラウザで `https://example.sakura.ne.jp/notify/subscribe.html` を開いて購読し、配信して届くこと（フォアグラウンド・バックグラウンド）。
4. Firebase の API キーを制限している場合は、本番ドメインを許可しておく（[11-firebase-setup.md](11-firebase-setup.md) の 6）。

## 完了の確認

- [ ] HTTPS で管理画面が開き、パスキーでログインできる
- [ ] `app/`・`config.ini`・鍵ファイルが Web から見えない
- [ ] 状態表示が「FCM: 送信有効 / トピック: notify」
- [ ] 本番 URL の受信ページで購読し、通知が届いた

次は [15-operations.md](15-operations.md)。
