# 14 本番サーバーへの設置（さくらのレンタルサーバー）

PHP か Python のバックエンドを、さくらのレンタルサーバーに CGI として置く。
このリポジトリ（Git）のフォルダから、必要なものを FTP ソフトでサーバーへアップロードする。

入口は 2 つに分ける。

- **利用者用の入口**（`www/notify/`）: 受信ページだけを返す。管理画面・ログイン画面・管理用の API は、ここからは存在しないもの（404）として扱う。利用者に案内する URL はこちらだけ。
- **管理者用の入口**（`www/<管理用フォルダ名>/`）: 管理画面とログイン画面だけを返す。受信ページは返さない。

どちらの入口も、同じアプリ本体（`app/`）と同じ `config.ini` を使う。

この手順書では、次の名前で書く。実際の値に置き換えて読む。

| 書き方 | 意味 | 例 |
|---|---|---|
| `<アカウント名>` | さくらのレンタルサーバーのアカウント名（初期ドメインの先頭部分） | `ryu-example` |
| `<リポジトリ>` | パソコン上のこのリポジトリのフォルダ | `C:\work\testsite`、`~/testsite` |
| `<秘密フォルダ>` | Git の外に作る、設定と鍵を置くフォルダ（4-2 で作る） | `~/fcm-notify-secrets` |
| `<リリース>` | GitHub Release からダウンロードした zip を展開したフォルダ（4-1） | `~/Downloads/fcm-notify-php-1.0.0` |
| `<管理用フォルダ名>` | 管理者用の入口のフォルダ名。推測されにくい名前にし、利用者には知らせない | `ops-7k3q9` |

## 1. 画面と URL

設置すると、次の画面が使えるようになる。

| 画面名（画面の見出し） | URL | 入口 | 使う人 | ログイン | できること |
|---|---|---|---|---|---|
| 受信ページ（通知の受信） | `https://<アカウント名>.sakura.ne.jp/notify/`（`/notify/subscribe.html` でも同じ） | 利用者用 | 利用者（通知を受け取る人） | 不要 | 「通知を受け取る」を押して、通知を受け取れるようにする |
| 管理画面（FCM 通知配信） | `https://<アカウント名>.sakura.ne.jp/<管理用フォルダ名>/` | 管理者用 | 管理者 | 必要（未ログインならログイン画面へ移る） | 通知を配信する、配信履歴を見る、パスキーを登録・削除する |
| ログイン画面（管理画面ログイン） | `https://<アカウント名>.sakura.ne.jp/<管理用フォルダ名>/login.html` | 管理者用 | 管理者 | 不要 | パスキー、またはメールのワンタイムパスワードでログインする |

- 利用者に案内するのは**受信ページの URL だけ**。受信ページには管理画面へのリンクや「管理」の文字は出ない。
- 利用者用の入口で `/notify/login.html` や `/notify/api/status` などを開いても 404 になり、管理画面があることは分からない。
- 管理者用のフォルダ名は、利用者用の入口からは分からない。推測されにくい名前にする（`admin`・`manage` などは避ける）。
- このほかに、受信ページが裏で読み込むもの（`/notify/firebase-messaging-sw.js`、`/notify/config.js`、`/notify/api/subscribe`）と、管理画面が使う API（`/<管理用フォルダ名>/api/...`、`/<管理用フォルダ名>/auth/...`）がある。直接開くものではない。

`config.ini` の `APP_ORIGIN` には、URL の**先頭部分だけ**（`https://<アカウント名>.sakura.ne.jp`）を書く。`/notify` や管理用フォルダ名は付けない（2 つの入口で共通）。

独自ドメインを使う場合:

- ドメインの公開フォルダが `www/` なら、URL は `https://<独自ドメイン>/notify/...`、`APP_ORIGIN` は `https://<独自ドメイン>`。
- 公開フォルダを `www/` 以外（例 `www/example/`）にしている場合は、以下の `www/notify/`・`www/<管理用フォルダ名>/` を `www/example/notify/`・`www/example/<管理用フォルダ名>/` に読み替える。公開フォルダは、コントロールパネルのドメインの設定で確認できる。
- パスキーは `APP_ORIGIN` のドメインに紐づく。後でドメインを変えるとパスキーの登録し直しが必要になるので、最初から本番のドメインで設置する。

## 2. 置き場所

### 2-1. 完成したときのサーバーのフォルダ

```
/home/<アカウント名>/                ← ホーム（Web からは見えない）
├── fcm-notify/
│   └── app/                         ← アプリ本体（Web からは見えない）
│       ├── config.ini               ← 設定（<秘密フォルダ> から）
│       ├── service-account.json     ← FCM の鍵（<秘密フォルダ> から。手順 7 で置く）
│       ├── firebase-web-config.json ← Web アプリ設定（<秘密フォルダ> から。手順 7 で置く）
│       ├── data/                    ← パスキーなどの保存先（自動で作られる）
│       ├── frontend/                ← 画面の HTML・JavaScript
│       ├── src/ と vendor/          ← PHP の場合
│       └── fcm_notify/ と lib/      ← Python の場合
└── www/                             ← 公開フォルダ（ここから下が Web に出る）
    ├── notify/                      ← 利用者用の入口 https://<アカウント名>.sakura.ne.jp/notify/
    │   ├── .htaccess
    │   └── index.php                ← Python の場合は index.cgi
    └── <管理用フォルダ名>/          ← 管理者用の入口 https://<アカウント名>.sakura.ne.jp/<管理用フォルダ名>/
        ├── .htaccess
        └── index.php                ← Python の場合は index.cgi
```

ポイントは 3 つ。

- **公開フォルダ `www/` に置くのは、2 つの入口それぞれの 2 ファイル（`.htaccess` と `index.php` / `index.cgi`）だけ。**
- 利用者用はリポジトリの `www/`、管理者用は `www-admin/` から取る。ファイル名は同じだが中身（入口の種類）が違うので、取り違えない。
- アプリ本体 `app/` は `www/` の**外**に置く。設定・鍵・パスキーが Web から見えないようにするため。

### 2-2. どのフォルダをどこに置くか（PHP）

| パソコン側（リポジトリのフォルダ） | サーバー側の置き場所 | Web から | パーミッション |
|---|---|---|---|
| `<リポジトリ>/fcm-notify/php/app/src/` | `/home/<アカウント名>/fcm-notify/app/src/` | 見えない | そのまま |
| `<リリース>/fcm-notify-php/app/vendor/`（4-1 で取得） | `/home/<アカウント名>/fcm-notify/app/vendor/` | 見えない | そのまま |
| `<リポジトリ>/fcm-notify/frontend/` | `/home/<アカウント名>/fcm-notify/app/frontend/` | 見えない | そのまま |
| `<リポジトリ>/fcm-notify/php/www/.htaccess` | `/home/<アカウント名>/www/notify/.htaccess` | 利用者用の入口 | `644` |
| `<リポジトリ>/fcm-notify/php/www/index.php` | `/home/<アカウント名>/www/notify/index.php` | 利用者用の入口 | `644` |
| `<リポジトリ>/fcm-notify/php/www-admin/.htaccess` | `/home/<アカウント名>/www/<管理用フォルダ名>/.htaccess` | 管理者用の入口 | `644` |
| `<リポジトリ>/fcm-notify/php/www-admin/index.php` | `/home/<アカウント名>/www/<管理用フォルダ名>/index.php` | 管理者用の入口 | `644` |
| `<秘密フォルダ>/config.ini` | `/home/<アカウント名>/fcm-notify/app/config.ini` | 見えない | **`600`** |

### 2-3. どのフォルダをどこに置くか（Python）

| パソコン側（リポジトリのフォルダ） | サーバー側の置き場所 | Web から | パーミッション |
|---|---|---|---|
| `<リポジトリ>/fcm-notify/python/app/fcm_notify/` | `/home/<アカウント名>/fcm-notify/app/fcm_notify/` | 見えない | そのまま |
| `<リリース>/fcm-notify-python/app/lib/`（4-1 で取得） | `/home/<アカウント名>/fcm-notify/app/lib/` | 見えない | そのまま |
| `<リポジトリ>/fcm-notify/frontend/` | `/home/<アカウント名>/fcm-notify/app/frontend/` | 見えない | そのまま |
| `<リポジトリ>/fcm-notify/python/www/.htaccess` | `/home/<アカウント名>/www/notify/.htaccess` | 利用者用の入口 | `644` |
| `<リポジトリ>/fcm-notify/python/www/index.cgi` | `/home/<アカウント名>/www/notify/index.cgi` | 利用者用の入口 | **`755`**（実行できるようにする） |
| `<リポジトリ>/fcm-notify/python/www-admin/.htaccess` | `/home/<アカウント名>/www/<管理用フォルダ名>/.htaccess` | 管理者用の入口 | `644` |
| `<リポジトリ>/fcm-notify/python/www-admin/index.cgi` | `/home/<アカウント名>/www/<管理用フォルダ名>/index.cgi` | 管理者用の入口 | **`755`** |
| `<秘密フォルダ>/config.ini` | `/home/<アカウント名>/fcm-notify/app/config.ini` | 見えない | **`600`** |

### 2-4. 画面のファイル（frontend）の置き方

**画面のファイルはビルド不要。Git の `fcm-notify/frontend/` をそのまま置く。** 素の HTML・CSS・JavaScript で、必要なライブラリ（`login/vendor/index.umd.min.js`）も Git に入っている。Firebase の SDK は受信ページを開いたブラウザが `www.gstatic.com` から読み込む。

- 置く場所は `app/` の直下（`/home/<アカウント名>/fcm-notify/app/frontend/`）。`src/`（PHP）や `fcm_notify/`（Python）の中ではない。
- フォルダ名は `frontend` のまま。**リネームしない**（アプリは `app/frontend/` を探す。別の名前・場所にするときだけ `config.ini` の `FRONTEND_DIR` で指定する）。
- 中のフォルダ構成も変えない。PHP・Python で同じものを使う。
- `frontend/` は `www/` の外にあるので、ブラウザから直接は開けない。どのファイルを返すかは入口が決める。

```
/home/<アカウント名>/fcm-notify/app/frontend/
├── public/               利用者用の入口だけが返す
│   ├── subscribe.html    受信ページ
│   └── style.css
├── login/                管理者用の入口が、ログインなしで返す
│   ├── login.html        ログイン画面
│   ├── login.js
│   ├── style.css
│   └── vendor/
│       └── index.umd.min.js
└── admin/                管理者用の入口が、ログイン後だけ返す
    ├── index.html        管理画面
    └── app.js
```

### 2-5. 置かないもの

リポジトリの次のものは Docker 用・開発用なので、サーバーには置かない。

- PHP: `fcm-notify/php/app/bin/`、`composer.json`、`composer.lock`、`fcm-notify/php/docker/`、`Dockerfile`
- Python: `fcm-notify/python/app/startup.py`、`requirements.txt`、`fcm-notify/python/docker/`、`Dockerfile`
- 共通: `fcm-notify/java/`、`fcm-notify/tests/`、`fcm-notify/scripts/`、`compose.yaml`

`app/data/` は、最初にアクセスしたときにサーバー上で自動で作られる（パーミッション `700`）。

## 3. 事前準備（コントロールパネル）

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

## 4. パソコンで準備する

### 4-1. 依存ライブラリを取得する

ライブラリのフォルダ（PHP の `vendor/`、Python の `lib/`）は Git に入っていない。
GitHub Actions の手動リリースで作った zip から取り出す（リリースの作り方は [fcm-notify/README.md](../../fcm-notify/README.md) の「リリース（GitHub Actions）」）。

1. ブラウザで GitHub のリポジトリを開き、右側の「Releases」→ 使うリリース（例「fcm-notify PHP 1.0.0」）を開く。
2. 「Assets」の `fcm-notify-php-1.0.0.zip`（Python は `fcm-notify-python-1.0.0.zip`）を押してダウンロードする。
3. zip を展開する。展開したフォルダが `<リリース>`。中に `fcm-notify-php/app/vendor/`（Python は `fcm-notify-python/app/lib/`）がある。

- リリースの zip は、Git のフォルダ（`src/`・`fcm_notify/`・`frontend/`・入口）と同じ内容も含んでいる。リリースを作ったときのコミットがリリースノートに書かれているので、Git 側も同じコミットに合わせておく。
- zip の中身だけで設置してもよい（この手順書の最後の「参考」）。

Docker がある場合は、リリースを使わずに手元で作ることもできる。リポジトリのフォルダで、使うバックエンドの方を実行する。

PHP:

```bash
docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/fcm-notify/php/app:/app" -w /app composer:2 \
  install --no-dev --no-interaction --optimize-autoloader --ignore-platform-reqs --no-scripts
```

→ `fcm-notify/php/app/vendor/` ができる。

Python:

```bash
docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD/fcm-notify/python/app:/app" -w /app python:3.8-slim \
  pip install --no-cache-dir --no-compile --target lib -r requirements.txt
```

→ `fcm-notify/python/app/lib/` ができる。

- 手元で作った場合は、2-2・2-3 と 5-3 の `<リリース>/fcm-notify-<バックエンド>/app/vendor`（`lib`）を、`<リポジトリ>/fcm-notify/<バックエンド>/app/vendor`（`lib`）に読み替える。どちらも `.gitignore` に入っているので、`git status` には出ない。
- ライブラリのバージョンが変わったとき（`composer.lock` か `requirements.txt` が変わったとき）は、新しいリリースを作って取得し直し、アップロードし直す。

### 4-2. 秘密フォルダと config.ini を作る

設定と鍵は、パスワード相当の情報を含むので、**リポジトリの外**にフォルダ（`<秘密フォルダ>`）を作ってまとめる。

1. リポジトリの外に `<秘密フォルダ>` を作る（例 `~/fcm-notify-secrets`）。
2. `<リポジトリ>/fcm-notify/config.sample.ini` を `<秘密フォルダ>/config.ini` にコピーする。
3. `config.ini` をテキストエディタで開き、次の項目を書き換える。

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

   - 最初は **FCM の行（`FCM_SERVICE_ACCOUNT_JSON_FILE` など）は `;` を付けたまま**にする。まず MOCK でログインまで確認する（手順 6）。
   - `SMTP_URL` は、Codespaces secrets に登録したものと同じ値でよい（Gmail のアプリパスワード入り）。
4. [11-firebase-setup.md](11-firebase-setup.md) で作った `service-account.json` と `firebase-web-config.json` も、このフォルダに移しておく（手順 7 で使う）。
5. `<管理用フォルダ名>` を決め、このフォルダのメモ（例 `memo.txt`）に書いておく。英小文字・数字・`-` で、推測されにくいもの（例 `ops-7k3q9`）。

## 5. アップロードする（FileZilla）

### 5-1. 接続する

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

### 5-2. フォルダを作る

右側（サーバー側）で、空いているところを右クリック →「ディレクトリの作成」で、次の 4 つを作る。

| 右側で開いておくフォルダ | 作るフォルダ名 | 結果 |
|---|---|---|
| `/home/<アカウント名>` | `fcm-notify` | `/home/<アカウント名>/fcm-notify` |
| `/home/<アカウント名>/fcm-notify` | `app` | `/home/<アカウント名>/fcm-notify/app` |
| `/home/<アカウント名>/www` | `notify` | `/home/<アカウント名>/www/notify` |
| `/home/<アカウント名>/www` | `<管理用フォルダ名>` | `/home/<アカウント名>/www/<管理用フォルダ名>` |

### 5-3. アップロードする

左側（パソコン側）でフォルダを開き、選んだものを右側にドラッグする。上から順に行う。

PHP の場合:

| 左側で開くフォルダ | 選ぶもの | 右側で開いておくフォルダ |
|---|---|---|
| `<リポジトリ>/fcm-notify/php/app` | `src` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<リリース>/fcm-notify-php/app` | `vendor` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<リポジトリ>/fcm-notify` | `frontend` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<秘密フォルダ>` | `config.ini` | `/home/<アカウント名>/fcm-notify/app` |
| `<リポジトリ>/fcm-notify/php/www` | `.htaccess` と `index.php` | `/home/<アカウント名>/www/notify` |
| `<リポジトリ>/fcm-notify/php/www-admin` | `.htaccess` と `index.php` | `/home/<アカウント名>/www/<管理用フォルダ名>` |

Python の場合:

| 左側で開くフォルダ | 選ぶもの | 右側で開いておくフォルダ |
|---|---|---|
| `<リポジトリ>/fcm-notify/python/app` | `fcm_notify` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<リリース>/fcm-notify-python/app` | `lib` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<リポジトリ>/fcm-notify` | `frontend` フォルダ | `/home/<アカウント名>/fcm-notify/app` |
| `<秘密フォルダ>` | `config.ini` | `/home/<アカウント名>/fcm-notify/app` |
| `<リポジトリ>/fcm-notify/python/www` | `.htaccess` と `index.cgi` | `/home/<アカウント名>/www/notify` |
| `<リポジトリ>/fcm-notify/python/www-admin` | `.htaccess` と `index.cgi` | `/home/<アカウント名>/www/<管理用フォルダ名>` |

- `.htaccess` は名前が `.` で始まるため、左側で見えないことがある。上部メニューの「サーバー」→「隠しファイルを強制表示」を選ぶか、パソコンの設定で隠しファイルを表示する。
- PHP の `vendor` はファイル数が多く、数分かかる。
- Python の `lib` に `__pycache__` フォルダがあれば、アップロードしなくてよい。

### 5-4. 入口ファイルの「app の場所」を書き換える（サーバー上で）

入口ファイルは、何も変えないと「入口と同じ階層の `app/`」（つまり `www/app/`）を探す。サーバー上のファイルを 1 行だけ書き換える。**2 つの入口の両方で行う。**
リポジトリのファイルは書き換えない（Git に差分が出るため）。

1. 右側で `/home/<アカウント名>/www/notify` を開く（2 回目は `/home/<アカウント名>/www/<管理用フォルダ名>`）。
2. `index.php`（Python は `index.cgi`）を右クリック →「表示/編集」を選ぶ。パソコンのテキストエディタで開く。
3. 次の行を書き換えて保存する。

   | バックエンド | 書き換える行（前） | 書き換えた後 |
   |---|---|---|
   | PHP | `$appDir = getenv('FCM_NOTIFY_APP_DIR') ?: __DIR__ . '/../app';` | `$appDir = '/home/<アカウント名>/fcm-notify/app';` |
   | Python | `APP_DIR = os.environ.get("FCM_NOTIFY_APP_DIR") or os.path.join(...)` | `APP_DIR = "/home/<アカウント名>/fcm-notify/app"` |

4. FileZilla に戻ると「ファイルが変更されました。サーバーにアップロードしますか？」のような確認が出るので、「はい」を押す。
5. もう一方の入口でも 1〜4 を行う。

- 書き換えるのは `app` の場所の行だけ。最後の行の `mode: 'public'` / `mode: 'admin'`（Python は `mode="public"` / `mode="admin"`）は入口の種類なので変えない。

- Python の `index.cgi` は、改行コードを **LF** のまま保存する（VS Code なら右下の表示が `LF`）。`CRLF` になると 500 エラーになる。
- Python の `index.cgi` の 1 行目 `#!/usr/local/bin/python3` は変えない（さくらの python3 の場所）。
- リポジトリを更新して入口ファイルをアップロードし直したときは、この書き換えをもう一度行う。

### 5-5. パーミッションを変える

右側でファイルを右クリック →「ファイルのパーミッション」を開き、「数値」の欄に値を入れて「OK」を押す。

| ファイル | 数値 |
|---|---|
| `/home/<アカウント名>/fcm-notify/app/config.ini` | `600` |
| `/home/<アカウント名>/www/notify/index.cgi`（Python のみ） | `755` |
| `/home/<アカウント名>/www/<管理用フォルダ名>/index.cgi`（Python のみ） | `755` |

### 5-6. 置けたか確認する

右側で、2-1 の図と同じになっていることを確認する。特に次の 4 点。

- [ ] `/home/<アカウント名>/www/notify/` と `/home/<アカウント名>/www/<管理用フォルダ名>/` に、それぞれ `.htaccess` と入口ファイルの 2 つだけがある
- [ ] `www/notify/` の入口ファイルの最後の行が `mode: 'public'`（Python は `mode="public"`）、`www/<管理用フォルダ名>/` が `admin` になっている
- [ ] `/home/<アカウント名>/www/` の中に `app` フォルダが**ない**
- [ ] `/home/<アカウント名>/fcm-notify/app/` に `config.ini` と `frontend/` がある

## 6. MOCK で動作確認（管理者）

1. 管理画面 `https://<アカウント名>.sakura.ne.jp/<管理用フォルダ名>/` を開くと、ログイン画面（`/<管理用フォルダ名>/login.html`）に移ること。
2. 初回は起動時の OTP メールがないので、ログイン画面の「ワンタイムパスワードを再送」を押す。
3. 届いた OTP でログインし、管理画面の「パスキーを登録」でパスキーを登録する。
4. 管理画面の状態表示が「FCM: MOCK（送信せず履歴のみ）」で、配信すると配信履歴に残ること。
5. 受信ページ `https://<アカウント名>.sakura.ne.jp/notify/` を開くと「通知の受信」が表示され、管理画面へのリンクや「管理」の文字がないこと。
6. Web から見えてはいけないものが見えないこと。次の URL を開き、どれも 403 か 404 になればよい。
   - `https://<アカウント名>.sakura.ne.jp/app/config.ini`（`app/` を誤って `www/` に置いていないか）
   - `https://<アカウント名>.sakura.ne.jp/notify/.htaccess`
   - `https://<アカウント名>.sakura.ne.jp/notify/config.ini`
   - `https://<アカウント名>.sakura.ne.jp/notify/login.html`（利用者用の入口からログイン画面が出ないか）
   - `https://<アカウント名>.sakura.ne.jp/notify/api/status`

うまくいかないとき:

| 症状 | 確認すること |
|---|---|
| 500 Internal Server Error | 入口ファイルの `app` の場所（5-4）。Python: `index.cgi` の 1 行目と `755`、改行コードが LF か。詳細はエラーログ（コントロールパネルのログ） |
| 画面が真っ白、または 404 | `app/frontend/` をアップロードしたか |
| `/notify/` で管理画面やログイン画面が出る | `www/notify/` に `www-admin/` の入口ファイルを置いている。`www/` の方を置き直す |
| 管理用フォルダで受信ページが出る、または全部 404 | `www/<管理用フォルダ名>/` に `www/` の入口ファイルを置いている。`www-admin/` の方を置き直す |
| POST だけ 403 になる | さくらの「WAF」が誤検知している。コントロールパネルの WAF ログを見て、該当するフォルダ（`/notify/` か `/<管理用フォルダ名>/`）で WAF を無効にする |
| OTP メールが届かない | `SMTP_URL` の形式。送信できなかった理由と OTP は、エラーログ（コントロールパネルのログ）に出る |
| パスキー登録で失敗 | `APP_ORIGIN` が実際の URL の origin と完全に一致しているか（`https://`、`www` の有無） |

## 7. FCM を有効にする（管理者）

1. FileZilla で、`<秘密フォルダ>` の 2 つのファイルを `/home/<アカウント名>/fcm-notify/app/` にアップロードし、それぞれパーミッションを `600` にする。
   - `service-account.json`
   - `firebase-web-config.json`
2. `<秘密フォルダ>/config.ini` で、FCM の行の先頭の `;` を外して書き換え、もう一度アップロードして上書きする（上書き後もパーミッションが `600` か確認する）。

   ```ini
   FCM_TOPIC="notify"
   FCM_SERVICE_ACCOUNT_JSON_FILE="/home/<アカウント名>/fcm-notify/app/service-account.json"
   FIREBASE_WEB_CONFIG_FILE="/home/<アカウント名>/fcm-notify/app/firebase-web-config.json"
   FCM_VAPID_KEY="B..."
   ```

3. 管理画面を再読み込みし、状態表示が「FCM: 送信有効 / トピック: notify」になること。
4. 自分のブラウザで受信ページ `https://<アカウント名>.sakura.ne.jp/notify/` を開いて購読し、管理画面から配信して届くこと（受信ページを開いたまま・閉じた状態の両方）。
5. Firebase の API キーを制限している場合は、本番ドメインを許可しておく（[11-firebase-setup.md](11-firebase-setup.md) の 6）。

## 8. 更新するとき

リポジトリを更新（`git pull`）した後は、変わったフォルダだけをアップロードし直す。

| 変わったもの | アップロードし直すもの |
|---|---|
| 画面（`fcm-notify/frontend/`） | `frontend` フォルダ |
| PHP の本体（`fcm-notify/php/app/src/`） | `src` フォルダ |
| Python の本体（`fcm-notify/python/app/fcm_notify/`） | `fcm_notify` フォルダ |
| ライブラリ（`composer.lock`・`requirements.txt`） | 新しいリリースの `vendor` / `lib` フォルダ（4-1） |
| 入口（`fcm-notify/*/www/`・`fcm-notify/*/www-admin/`） | 変わった方の入口ファイルと `.htaccess`。入口ファイルは 5-4 の書き換えをもう一度行う |

`config.ini`、鍵ファイル、`app/data/` は上書きしない。`app/data/` を消すと、登録したパスキーが消える。

## 完了の確認

- [ ] HTTPS で管理画面が開き、パスキーでログインできる
- [ ] `app/`・`config.ini`・鍵ファイルが Web から見えない
- [ ] 状態表示が「FCM: 送信有効 / トピック: notify」
- [ ] 本番 URL の受信ページで購読し、通知が届いた

次は [15-operations.md](15-operations.md)。

## 参考: リリースの zip だけで置く場合

リリースの zip（4-1）には、ライブラリと `frontend/` まで入った一式が入っている。手元で `bash fcm-notify/scripts/package.sh php`（または `python`）を実行しても、同じものが `fcm-notify/dist/` にできる。
展開した `fcm-notify-<php|python>/app/` の中身を `/home/<アカウント名>/fcm-notify/app/` に、`www/` の中の 2 ファイルを `/home/<アカウント名>/www/notify/` に、`www-admin/` の中の 2 ファイルを `/home/<アカウント名>/www/<管理用フォルダ名>/` に置けば、2-2・2-3 と同じ結果になる（`config.ini` と 5-4 の書き換えは同じく必要）。
