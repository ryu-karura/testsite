# fcm-notify

管理画面からタイトルと本文を入力し、FCM（Firebase Cloud Messaging）のトピックへプッシュ通知を配信するアプリ。
バックエンドは Python・PHP・Java の 3 実装があり、どれも同じ API・同じ画面（`frontend/`）で動く。共通仕様は [docs/fcm-notify/01-api.md](../docs/fcm-notify/01-api.md)。
MOCK から本番運用までの手順は [docs/fcm-notify/10-rollout-plan.md](../docs/fcm-notify/10-rollout-plan.md) から順に進める。

- **PHP / Python**: Apache の CGI として動く。さくらのレンタルサーバーなど、CGI と `.htaccess` が使える共用サーバーに置ける。
- **Java**: Spring Boot 2.7 の実行可能 WAR（Java 17 以上、Tomcat 9）。`java -jar` で単独起動しても、Tomcat などに WAR として配置してもよい。
- FCM のサービスアカウント鍵が未設定なら MOCK（実際には送らず履歴にだけ残す）。
- 管理画面の認証は 2 通り。`ADMIN_PASS` を設定すると Basic 認証、空ならメールのワンタイムパスワード（15 分）でログインし、パスキーを登録すると以降はパスキーで永続ログイン。

## 構成

```
fcm-notify/
├── frontend/            共通フロントエンド（admin/ は要ログイン、public/ は公開）
├── php/
│   ├── app/             アプリ本体（Slim 4。composer で vendor/ を入れる）
│   └── www/             公開ディレクトリに置く: index.php と .htaccess
├── python/
│   ├── app/             アプリ本体（標準ライブラリ + 純 Python の依存を lib/ に入れる）
│   └── www/             公開ディレクトリに置く: index.cgi と .htaccess
├── java/                Spring Boot（pom.xml。frontend/ を WAR に同梱）
├── config.sample.ini    レンタルサーバー用の設定の見本
├── compose.yaml         Docker 起動（profile: python / php / java / java-tomcat）
├── scripts/start.sh     Docker で起動（Codespaces からも呼ばれる）
├── scripts/package.sh   レンタルサーバーに置く一式（zip）を作る
└── tests/run.sh         E2E テスト
```

## Docker で動かす

```bash
cd fcm-notify
cp .env.example .env          # BACKEND=python|php|java|java-tomcat などを設定
bash scripts/start.sh         # または: bash scripts/start.sh php
```

- 管理画面は http://localhost:8090/ 。
- ワンタイムパスワードは `SMTP_URL`・`ADMIN_EMAIL` があればメールで届く。無ければログに出る: `docker compose --profile python logs python`
- 認証状態（パスキー）はバックエンドごとの volume（`python-data` など）に残る。

### GitHub Codespaces

ブランチを選んで **Code → Codespaces → New with options** → Dev container configuration で **fcm-notify** を選ぶ。
起動時に `scripts/start.sh` が実行され、ポート 8090 を Public にする。設定は Codespaces secrets（`SMTP_URL`・`MAIL_FROM`・`ADMIN_EMAIL`・`ADMIN_PASS`・`BACKEND`・FCM 関係）で渡す。

## レンタルサーバーに置く（PHP / Python）

### 1. 一式を作る

```bash
cd fcm-notify
bash scripts/package.sh php      # → dist/fcm-notify-php.zip
bash scripts/package.sh python   # → dist/fcm-notify-python.zip
```

Docker で依存ライブラリまで入れた zip ができる。中身は `app/`（アプリ本体）と `www/`（入口）。
Python の依存（`ecdsa`・`rsa`・`pyasn1`）は純 Python なので、サーバー側でのコンパイルは要らない。

### 2. アップロード

さくらのレンタルサーバーで `https://<アカウント>.sakura.ne.jp/notify/` に置く例（Git のフォルダごとの置き場所・画面と URL・パーミッションの一覧と FTP での手順は [docs/fcm-notify/14-deploy-sakura.md](../docs/fcm-notify/14-deploy-sakura.md)）:

```
/home/<アカウント>/fcm-notify/app/        ← zip の app/（公開ディレクトリの外）
/home/<アカウント>/www/notify/index.php   ← zip の www/ の中身（Python は index.cgi）
/home/<アカウント>/www/notify/.htaccess
```

- `index.php` / `index.cgi` の中の `app` の場所を、置いた場所に合わせて書き換える（既定は `www/` の 1 つ上の `app/`）。
  - PHP: `$appDir = getenv('FCM_NOTIFY_APP_DIR') ?: __DIR__ . '/../app';`
  - Python: `APP_DIR = ... os.path.join(os.path.dirname(...), "..", "app")`
  - 上の例なら `'/home/<アカウント>/fcm-notify/app'` と絶対パスで書くのが確実。
- Python は `index.cgi` のパーミッションを **755** にし、1 行目を `#!/usr/local/bin/python3`（さくらの python3 の場所）のままにする。改行コードは LF。
- 公開ディレクトリにはこの 2 ファイルだけを置く。`app/`（設定・パスキー・依存ライブラリ）は Web から見えない場所に置く。

### 3. 設定

`app/config.sample.ini` をコピーして `app/config.ini` を作り、少なくとも次を書く。

- `APP_ORIGIN`: ブラウザから見た origin（例 `https://<アカウント>.sakura.ne.jp`）。パスキーはこのホスト名に紐づく。サブディレクトリのパスは書かない。
- `ADMIN_PASS`（Basic 認証にする場合）、またはメール設定 `SMTP_URL`・`MAIL_FROM`・`ADMIN_EMAIL`。
- FCM を使う場合は、サービスアカウント鍵を `app/` に置き、`FCM_SERVICE_ACCOUNT_JSON_FILE` に絶対パスを書く。

### 4. 最初のログイン（ADMIN_PASS が空のとき）

Docker と違い「起動時」が無いため、ログイン画面の **ワンタイムパスワードを再送** を押すと OTP がメールで届く。
ログイン後に管理画面の「パスキーを登録」で登録すると、以降はパスキーでログインできる。

## Java（Spring Boot）

前提: **Java 17 以上、Tomcat 9**（Servlet 4.0 / `javax.servlet`）。Tomcat 9 で動かすため Spring Boot は 2.7 系（`javax` を使う最後の版）を使う。Tomcat 10 以降（`jakarta.servlet`）には配置できない。

```bash
cd fcm-notify/java
mvn package                          # → target/fcm-notify.war
DATA_DIR=./data APP_ORIGIN=http://localhost:8080 java -jar target/fcm-notify.war
```

- WAR 配置: `target/fcm-notify.war` を Tomcat 9（Java 17 以上で起動したもの）の `webapps/` に置く。
  - `ROOT.war` にするとルート、`notify.war` にすると `/notify/` で動く。
  - 設定は Tomcat の環境変数・`-D` システムプロパティ、または `FCM_NOTIFY_CONFIG` で指定した `config.ini`。
  - `DATA_DIR` は書き込める絶対パスにする（既定の `data` は Tomcat の作業ディレクトリからの相対パス）。
- Docker では `java`（単独起動）と `java-tomcat`（Tomcat に配置）の 2 つの profile がある。
- Spring Boot 2.7 はオープンソース版のサポートが 2023 年 11 月に終了している。組み込み Tomcat（9.0.125）と Spring Framework（5.3.39）は `pom.xml` で新しい版に上げてあるが、Spring Boot 本体の修正は今後出ない。
- OTP・チャレンジ・配信履歴はメモリに持つため、複数台に分散させる構成には向かない。

## リリース（GitHub Actions）

依存ライブラリ込みの一式を、手動実行の GitHub Actions で作り、GitHub Release に公開する。バックエンドごとに別のワークフローになっている。

| ワークフロー（Actions タブでの名前） | ファイル | 公開されるもの | タグ |
|---|---|---|---|
| Release: fcm-notify PHP | [.github/workflows/release-fcm-notify-php.yml](../.github/workflows/release-fcm-notify-php.yml) | `fcm-notify-php-<版>.zip`（`app/vendor/` 入り） | `fcm-notify-php-v<版>` |
| Release: fcm-notify Python | [.github/workflows/release-fcm-notify-python.yml](../.github/workflows/release-fcm-notify-python.yml) | `fcm-notify-python-<版>.zip`（`app/lib/` 入り） | `fcm-notify-python-v<版>` |
| Release: fcm-notify Java | [.github/workflows/release-fcm-notify-java.yml](../.github/workflows/release-fcm-notify-java.yml) | `fcm-notify-java-<版>.war`（依存ライブラリと画面入り）、`config.sample.ini` | `fcm-notify-java-v<版>` |

どれにも SHA-256 のチェックサム（`.sha256`）が付く。zip の中身は `scripts/package.sh` で作るものと同じ。

実行のしかた:

1. GitHub のリポジトリで「Actions」タブを開く。
2. 左の一覧から、使うワークフロー（例「Release: fcm-notify PHP」）を選ぶ。
3. 右側の「Run workflow」を押し、次を入れて緑の「Run workflow」を押す。
   - Use workflow from: リリースするブランチ
   - バージョン: `1.0.0` の形（`1.0.0-rc.1` のような形も可）。同じバージョンを 2 回は作れない
   - プレリリースとして公開する: 試しに作るときはチェックを入れる
4. 終わると、リポジトリの「Releases」に公開される。実行結果の「Summary」にもリンクが出る。

注意:

- 手動実行のワークフローは、**既定のブランチにワークフローのファイルがあるとき**だけ「Actions」タブに出る。
- リポジトリは非公開なので、実行時間は GitHub の無料枠（非公開リポジトリ用）から引かれる。

## テスト

```bash
bash fcm-notify/tests/run.sh python   # php / java / java-tomcat も同じ
```

Docker でバックエンドとテスト用メールサーバー（Mailpit）を起動し、Playwright で OTP ログイン、パスキー登録とログイン（仮想認証器）、配信、Basic 認証、`SMTP_URL` の値がログに出ないことなどを確かめる。
