# 14 本番サーバーへの設置（さくらのレンタルサーバー）

PHP か Python のバックエンドを、さくらのレンタルサーバーに CGI として置く。
一式の中身と置き方の基本は [fcm-notify/README.md](../../fcm-notify/README.md) の「レンタルサーバーに置く」も参照。

この手順書では、次の名前で書く。実際の値に置き換えて読む。

| 書き方 | 意味 | 例 |
|---|---|---|
| `<アカウント名>` | さくらのレンタルサーバーのアカウント名（初期ドメインの先頭部分） | `ryu-example` |
| `<バックエンド>` | `php` か `python` | `php` |

作業はパソコンで行い、SSH のコマンドは使わない（FTP ソフトでアップロードする）。SSH を使う場合の方法は最後の「参考」にある。

## 1. 置き場所と URL の一覧

### 1-1. 完成したときのサーバーのフォルダ

```
/home/<アカウント名>/                ← ホーム（Web からは見えない）
├── fcm-notify/
│   └── app/                         ← アプリ本体（Web からは見えない）
│       ├── config.ini               ← 設定（自分で作る）
│       ├── service-account.json     ← FCM の鍵（段階 6 で置く）
│       ├── firebase-web-config.json ← Web アプリ設定（段階 6 で置く）
│       ├── data/                    ← パスキーなどの保存先（自動で作られる）
│       ├── frontend/                ← 画面の HTML・JavaScript
│       ├── src/ と vendor/          ← PHP の場合
│       └── fcm_notify/ と lib/      ← Python の場合
└── www/                             ← 公開フォルダ（ここから下が Web に出る）
    └── notify/                      ← https://<アカウント名>.sakura.ne.jp/notify/
        ├── .htaccess
        └── index.php                ← Python の場合は index.cgi
```

ポイントは 2 つ。

- **公開フォルダ `www/` に置くのは、入口の 2 ファイル（`.htaccess` と `index.php` / `index.cgi`）だけ。**
- アプリ本体 `app/` は `www/` の**外**に置く。設定・鍵・パスキーが Web から見えないようにするため。

### 1-2. どのフォルダをどこに置くか

パソコン側は、手順 2 で作る zip を展開したフォルダ `fcm-notify-<バックエンド>/` の中。

| パソコン側（zip の中） | サーバー側の置き場所 | Web から | パーミッション |
|---|---|---|---|
| `fcm-notify-<バックエンド>/app/` フォルダ（中身ごと） | `/home/<アカウント名>/fcm-notify/app/` | 見えない | そのまま |
| `fcm-notify-<バックエンド>/www/.htaccess` | `/home/<アカウント名>/www/notify/.htaccess` | 入口 | `644` |
| `fcm-notify-php/www/index.php`（PHP） | `/home/<アカウント名>/www/notify/index.php` | 入口 | `644` |
| `fcm-notify-python/www/index.cgi`（Python） | `/home/<アカウント名>/www/notify/index.cgi` | 入口 | **`755`**（実行できるようにする） |
| `app/config.ini`（手順 3 で作る） | `/home/<アカウント名>/fcm-notify/app/config.ini` | 見えない | **`600`** |
| `service-account.json`（[11](11-firebase-setup.md) で作った鍵） | `/home/<アカウント名>/fcm-notify/app/service-account.json` | 見えない | **`600`** |
| `firebase-web-config.json`（[11](11-firebase-setup.md) で作った設定） | `/home/<アカウント名>/fcm-notify/app/firebase-web-config.json` | 見えない | `600` |

- `www/` フォルダそのものではなく、**`www/` の中の 2 ファイル**を、サーバーの `www/notify/` に入れる。
- `app/data/` は、最初にアクセスしたときに自動で作られる（パーミッション `700`）。
- `config.sample.ini`・`composer.json`・`requirements.txt` は置いたままでよい（Web からは見えない）。

### 1-3. URL

| URL | 中身 | 使う人 |
|---|---|---|
| `https://<アカウント名>.sakura.ne.jp/notify/` | 管理画面（未ログインならログイン画面へ移る） | 管理者 |
| `https://<アカウント名>.sakura.ne.jp/notify/login.html` | ログイン画面（OTP・パスキー） | 管理者 |
| `https://<アカウント名>.sakura.ne.jp/notify/subscribe.html` | 受信ページ（通知の購読） | 受信者に案内する URL |
| `https://<アカウント名>.sakura.ne.jp/notify/firebase-messaging-sw.js` | 通知を受け取る Service Worker（受信ページが自動で読む） | — |

`config.ini` の `APP_ORIGIN` には、URL の**先頭部分だけ**（`https://<アカウント名>.sakura.ne.jp`）を書く。`/notify` は付けない。

独自ドメインを使う場合:

- ドメインの公開フォルダが `www/` なら、URL は `https://<独自ドメイン>/notify/`、`APP_ORIGIN` は `https://<独自ドメイン>`。
- ドメインの公開フォルダを `www/` 以外（例 `www/example/`）にしている場合は、`www/notify/` の代わりに `www/example/notify/` に置く。
- 公開フォルダは、コントロールパネルのドメインの設定で確認できる。
- パスキーは `APP_ORIGIN` のドメインに紐づく。後でドメインを変えるとパスキーの登録し直しが必要になるので、最初から本番のドメインで設置する。

## 2. 事前準備（コントロールパネル）

1. **HTTPS で開けることを確認する**
   - パスキーと Web Push はどちらも HTTPS が必須。
   - 初期ドメイン（`<アカウント名>.sakura.ne.jp`）は最初から HTTPS で使える。
   - 独自ドメインを使う場合は、ドメインの設定で無料 SSL を有効にし、`https://` で開けるようになるまで待つ。
2. **FTP の接続情報を確認する**
   - サーバー名: `<アカウント名>.sakura.ne.jp`
   - ユーザー名: `<アカウント名>`
   - パスワード: サーバーのパスワード（契約時の「仮登録完了のお知らせ」メールに書かれているもの。変更した場合はその値）
3. **FTP ソフトを入れる**
   - この手順書では FileZilla（無料）を使う。https://filezilla-project.org/ から「FileZilla Client」を入れる。
   - 他の FTP ソフトでもよい。SFTP（ポート 22）で接続できるものを使う。

## 3. パソコンで準備する

### 3-1. 一式を作る

リポジトリのフォルダで次を実行する（Docker が必要）。Claude に頼んでもよい。

```bash
bash fcm-notify/scripts/package.sh php      # Python なら python
```

`fcm-notify/dist/fcm-notify-php.zip` ができる。これをパソコン上の作業用フォルダに展開すると、`fcm-notify-php/app/` と `fcm-notify-php/www/` が出てくる。

### 3-2. 入口ファイルの「app の場所」を書き換える

入口ファイルは、何も変えないと「入口と同じ階層の `app/`」（つまり `www/app/`、Web から見える場所）を探してしまう。
アップロード前に、テキストエディタ（メモ帳、VS Code など）で 1 行だけ書き換える。

| バックエンド | ファイル | 書き換える行（前） | 書き換えた後 |
|---|---|---|---|
| PHP | `www/index.php` | `$appDir = getenv('FCM_NOTIFY_APP_DIR') ?: __DIR__ . '/../app';` | `$appDir = '/home/<アカウント名>/fcm-notify/app';` |
| Python | `www/index.cgi` | `APP_DIR = os.environ.get("FCM_NOTIFY_APP_DIR") or os.path.join(...)` | `APP_DIR = "/home/<アカウント名>/fcm-notify/app"` |

- Python の `index.cgi` は、保存するときの改行コードを **LF** のままにする（VS Code なら右下の表示が `LF`）。`CRLF` になると 500 エラーになる。
- Python の `index.cgi` の 1 行目 `#!/usr/local/bin/python3` は変えない（さくらの python3 の場所）。

### 3-3. config.ini を作る

`app/config.sample.ini` をコピーして、同じ `app/` の中に `config.ini` という名前で保存し、次の項目を書き換える。

```ini
[fcm-notify]
APP_ORIGIN="https://<アカウント名>.sakura.ne.jp"
DATA_DIR="data"
ADMIN_USER="admin"
ADMIN_PASS=""
SMTP_URL="smtps://you%40gmail.com:アプリパスワード@smtp.gmail.com:465"
MAIL_FROM="fcm-notify <you@gmail.com>"
ADMIN_EMAIL="you@gmail.com"
GITHUB_USER="admin"
FCM_TOPIC="notify"
```

- 最初は **FCM の行（`FCM_SERVICE_ACCOUNT_JSON_FILE` など）は `;` を付けたまま**にする。まず MOCK でログインまで確認する（手順 5）。
- `SMTP_URL` は、Codespaces secrets に登録したものと同じ値でよい（Gmail のアプリパスワード入り）。
- このファイルにはパスワードが入る。チャットに貼ったり、Git にコミットしたりしない。

## 4. アップロードする（FileZilla）

### 4-1. 接続する

1. FileZilla を起動し、上部の入力欄に次を入れて「クイック接続」を押す。

   | 欄 | 値 |
   |---|---|
   | ホスト | `sftp://<アカウント名>.sakura.ne.jp` |
   | ユーザー名 | `<アカウント名>` |
   | パスワード | サーバーのパスワード |
   | ポート | `22` |

2. 初回は「不明なホスト鍵」の確認が出るので、「OK」を押す。
3. 右側（サーバー側）に `/home/<アカウント名>` の中身が表示される。`www` フォルダがあることを確認する。
4. 上部メニューの「転送」→「転送タイプ」で「バイナリ」を選ぶ（改行コードを変えずに送るため）。

### 4-2. フォルダを作る

右側（サーバー側）で、空いているところを右クリック →「ディレクトリの作成」で、次の 2 つを作る。

| 作る場所（右側で開いておくフォルダ） | 作るフォルダ名 | 結果 |
|---|---|---|
| `/home/<アカウント名>` | `fcm-notify` | `/home/<アカウント名>/fcm-notify` |
| `/home/<アカウント名>/www` | `notify` | `/home/<アカウント名>/www/notify` |

### 4-3. アップロードする

左側（パソコン側）で展開したフォルダを開き、右側にドラッグする。

| 左側で選ぶもの | 右側で開いておくフォルダ |
|---|---|
| `fcm-notify-<バックエンド>/app` フォルダ | `/home/<アカウント名>/fcm-notify` |
| `fcm-notify-<バックエンド>/www` の中の `.htaccess` と `index.php`（または `index.cgi`） | `/home/<アカウント名>/www/notify` |

- `.htaccess` は名前が `.` で始まるため、左側で見えないことがある。上部メニューの「サーバー」→「隠しファイルを強制表示」を選ぶか、パソコンの設定で隠しファイルを表示する。
- `app` フォルダは PHP の場合ファイル数が多く、数分かかる。

### 4-4. パーミッションを変える

右側でファイルを右クリック →「ファイルのパーミッション」を開き、「数値」の欄に値を入れて「OK」を押す。

| ファイル | 数値 |
|---|---|
| `/home/<アカウント名>/fcm-notify/app/config.ini` | `600` |
| `/home/<アカウント名>/www/notify/index.cgi`（Python のみ） | `755` |

### 4-5. 置けたか確認する

右側で、1-1 の図と同じになっていることを確認する。特に次の 3 点。

- [ ] `/home/<アカウント名>/www/notify/` に `.htaccess` と入口ファイルの 2 つだけがある
- [ ] `/home/<アカウント名>/www/` の中に `app` フォルダが**ない**
- [ ] `/home/<アカウント名>/fcm-notify/app/config.ini` がある

## 5. MOCK で動作確認

1. `https://<アカウント名>.sakura.ne.jp/notify/` を開くと、ログイン画面（`/notify/login.html`）に移ること。
2. 初回は起動時の OTP メールがないので、ログイン画面の「ワンタイムパスワードを再送」を押す。
3. 届いた OTP でログインし、管理画面の「パスキーを登録」でパスキーを登録する。
4. 状態表示が「FCM: MOCK（送信せず履歴のみ）」で、配信すると履歴に残ること。
5. Web から見えてはいけないものが見えないこと。次の URL を開き、どれも 403 か 404 になればよい。
   - `https://<アカウント名>.sakura.ne.jp/app/config.ini`（`app/` を誤って `www/` に置いていないか）
   - `https://<アカウント名>.sakura.ne.jp/notify/.htaccess`
   - `https://<アカウント名>.sakura.ne.jp/notify/config.ini`

うまくいかないとき:

| 症状 | 確認すること |
|---|---|
| 500 Internal Server Error | 入口ファイルの `app/` の場所（3-2）。Python: `index.cgi` の 1 行目と `755`、改行コードが LF か。詳細はエラーログ（コントロールパネルのログ） |
| POST だけ 403 になる | さくらの「WAF」が誤検知している。コントロールパネルの WAF ログを見て、`/notify/` で WAF を無効にする |
| OTP メールが届かない | `SMTP_URL` の形式。送信できなかった理由と OTP は、エラーログ（コントロールパネルのログ）に出る |
| パスキー登録で失敗 | `APP_ORIGIN` が実際の URL の origin と完全に一致しているか（`https://`、`www` の有無） |

## 6. FCM を有効にする

1. FileZilla で、[11-firebase-setup.md](11-firebase-setup.md) で作った 2 つのファイルを `/home/<アカウント名>/fcm-notify/app/` にアップロードし、パーミッションを `600` にする（1-2 の表）。
   - `service-account.json`
   - `firebase-web-config.json`
2. パソコンの `config.ini` で、FCM の行の先頭の `;` を外して書き換え、もう一度アップロードして上書きする（上書き後もパーミッションが `600` か確認する）。

   ```ini
   FCM_TOPIC="notify"
   FCM_SERVICE_ACCOUNT_JSON_FILE="/home/<アカウント名>/fcm-notify/app/service-account.json"
   FIREBASE_WEB_CONFIG_FILE="/home/<アカウント名>/fcm-notify/app/firebase-web-config.json"
   FCM_VAPID_KEY="B..."
   ```

3. 管理画面を再読み込みし、状態表示が「FCM: 送信有効 / トピック: notify」になること。
4. 自分のブラウザで `https://<アカウント名>.sakura.ne.jp/notify/subscribe.html` を開いて購読し、配信して届くこと（フォアグラウンド・バックグラウンド）。
5. Firebase の API キーを制限している場合は、本番ドメインを許可しておく（[11-firebase-setup.md](11-firebase-setup.md) の 6）。

## 完了の確認

- [ ] HTTPS で管理画面が開き、パスキーでログインできる
- [ ] `app/`・`config.ini`・鍵ファイルが Web から見えない
- [ ] 状態表示が「FCM: 送信有効 / トピック: notify」
- [ ] 本番 URL の受信ページで購読し、通知が届いた

次は [15-operations.md](15-operations.md)。

## 参考: SSH で置く場合

コントロールパネルで SSH を使える場合は、FileZilla の代わりに次でも置ける（手順 3 で入口ファイルと `config.ini` を準備し、zip にし直してアップロードした後）。

```bash
cd ~
unzip -o fcm-notify-php.zip -d fcm-notify-tmp          # Python なら fcm-notify-python.zip
mkdir -p fcm-notify www/notify
cp -R fcm-notify-tmp/fcm-notify-php/app fcm-notify/
cp fcm-notify-tmp/fcm-notify-php/www/.htaccess fcm-notify-tmp/fcm-notify-php/www/index.php www/notify/
chmod 600 fcm-notify/app/config.ini
# Python のときだけ: chmod 755 www/notify/index.cgi
rm -rf fcm-notify-tmp fcm-notify-php.zip
which python3 && python3 --version                     # Python のとき: 3.8 以上で /usr/local/bin/python3 か確認
```
