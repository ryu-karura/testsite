# fcm-notify バックエンド共通仕様

Python / PHP / Java の 3 実装は、すべてこの仕様に従う。フロントエンド（`fcm-notify/frontend/`）は共通で、どのバックエンドに切り替えても同じ画面・同じ動作になる。

## 実行形態

| 実装 | 形態 | 状態の持ち方 |
|---|---|---|
| PHP | Apache の CGI（php-cgi）。入口 `www/index.php` と `.htaccess` | OTP・チャレンジ・履歴は `DATA_DIR/runtime/*.json`（ファイルロック） |
| Python | Apache の CGI（`wsgiref.handlers.CGIHandler`）。入口 `www/index.cgi` と `.htaccess`。標準ライブラリ＋純 Python の依存のみ、Python 3.8 以上 | 同上 |
| Java | Spring Boot 2.7 の実行可能 WAR（Java 17 以上、Tomcat 9）。`java -jar` 単独起動、または Tomcat などに WAR 配置 | メモリ（再起動で失効） |

- PHP / Python はレンタルサーバー（さくら等）に置けるよう、アプリ本体 `app/` を公開ディレクトリの外に、入口 `www/` の中身だけを公開ディレクトリに置く。
- サブディレクトリに置いてもよい（例: `https://example.com/notify/`）。設置パスは CGI の `SCRIPT_NAME`（Java はコンテキストパス）から求め、リダイレクト先と Cookie の `Path` に使う。
- Docker では、PHP / Python のコンテナ起動時に環境変数から `config.ini` を生成し、`runtime/` を消去してから起動時処理（OTP 送信）を行う。

## 設定

値は「環境変数 → `config.ini`」の順に探す（Java は環境変数・Java システムプロパティ・Spring の設定を先に見る）。`config.ini` は `[fcm-notify]` セクションに `KEY="value"` で書く（見本: `fcm-notify/config.sample.ini`）。

- `config.ini` の場所: 環境変数 `FCM_NOTIFY_CONFIG`。無ければ PHP / Python は `app/config.ini`。
- JSON 値（`FCM_SERVICE_ACCOUNT_JSON`・`FIREBASE_WEB_CONFIG`）は `<名前>_FILE` にファイルの絶対パスを書いてもよい。
- 相対パスは PHP / Python では `app/` から、Java では作業ディレクトリから。

| 変数 | 既定値 | 内容 |
|---|---|---|
| `PORT` | `8080` | Java の単独起動時の待受ポート（PHP / Python は Apache の設定） |
| `FRONTEND_DIR` | `frontend` | PHP / Python: `admin/` と `public/` を含むフロントエンドのディレクトリ（Java は WAR に同梱） |
| `DATA_DIR` | `data`（Docker では `/data`） | 認証状態ファイル `auth-state.json` と `runtime/` の保存先。公開ディレクトリの外に置く |
| `APP_ORIGIN` | `http://localhost:8090` | ブラウザから見た origin。パスキーの RP ID と Cookie の Secure 判定に使う |
| `ADMIN_USER` / `ADMIN_PASS` | `admin` / 空 | `ADMIN_PASS` があれば Basic 認証、空なら OTP＋パスキー |
| `SMTP_URL` | 空 | `smtps://user:pass@host:port` または `smtp://...`（ユーザー名の `@` は `%40`。認証なしの中継なら `smtp://host:port`） |
| `MAIL_FROM` | 空 | 送信元 |
| `ADMIN_EMAIL` / `OWNER_EMAIL` | 空 | OTP の宛先（`ADMIN_EMAIL` 優先） |
| `GITHUB_USER` | 空 | パスキーのユーザー名とメールの宛名 |
| `FCM_TOPIC` | `notify` | 配信先トピック |
| `FCM_SERVICE_ACCOUNT_JSON` | 空 | サービスアカウント鍵 JSON。空なら MOCK |
| `FIREBASE_WEB_CONFIG` / `FCM_VAPID_KEY` | 空 | 受信ページ用。FCM と合わせて 3 つそろうと受信ページが有効 |

## ルーティング

### 公開（認証なし）

| メソッド | パス | 内容 |
|---|---|---|
| GET | `/login.html` `/login.js` `/subscribe.html` `/style.css` `/vendor/*` | `FRONTEND_DIR/public` の静的ファイル |
| GET | `/config.js` | `window.APP_CONFIG = {subscribeEnabled, firebase, vapidKey};`（受信ページの表示名は [02-subscribe-screen.md](02-subscribe-screen.md) で追加予定） |
| GET | `/firebase-messaging-sw.js` | 受信ページ用 Service Worker。無効時 404 |
| POST | `/api/subscribe` | `{token}` → トピック購読。`{success, errors}`。無効時 404 |
| GET | `/auth/info` | `{mode, loggedIn, hasPasskeys, mailTo, mailEnabled}`（Basic モードでは `{mode:"basic"}`） |
| POST | `/auth/otp/send` | OTP 再発行・送信。60 秒以内の再送は 429 |
| POST | `/auth/otp/verify` | `{code}` → 成功で OTP セッション Cookie |
| POST | `/auth/passkey/login/options` | `{challengeId, options}`（`PublicKeyCredentialRequestOptionsJSON`） |
| POST | `/auth/passkey/login/verify` | `{challengeId, response}` → 成功でパスキーセッション Cookie |
| POST | `/auth/logout` | Cookie を消す |

### 要ログイン

| メソッド | パス | 内容 |
|---|---|---|
| GET | `/`、`/index.html`、`/app.js` | `FRONTEND_DIR/admin` の静的ファイル |
| GET | `/api/status` | `{backend, fcmMode, topic, subscribeEnabled, authMode}` |
| GET | `/api/history` | 配信履歴（新しい順、最大 100 件。Docker では起動時に消える） |
| POST | `/api/notify` | `{title, body}` → 配信。成功で履歴の 1 件を返す |
| GET | `/auth/session` | `{kind, expiresAt, passkeys:[{id,name,createdAt,lastUsedAt}]}` |
| POST | `/auth/passkey/register/options` | `{challengeId, options}`（`PublicKeyCredentialCreationOptionsJSON`） |
| POST | `/auth/passkey/register/verify` | `{challengeId, response, name}` → 登録し、パスキーセッションに切り替え |
| DELETE | `/auth/passkeys/{id}` | `{deleted}` |

未ログイン時の応答:

- OTP＋パスキーモード: `/api/*`・`/auth/*` は 401 `{"error":"login required"}`、それ以外の GET は `/login.html` へ 302。
- Basic モード: 401 ＋ `WWW-Authenticate: Basic realm="fcm-notify admin", charset="UTF-8"`。

エラーは常に `{"error": "<日本語メッセージ>"}` で返す。

## 配信（`POST /api/notify`）

- `title`（100 文字以内）と `body`（1000 文字以内）は前後の空白を除いて扱う。両方空なら 400。
- FCM: トピック宛てに `notification: {title, body}` を送る。MOCK のときは送らない。
- 応答・履歴の 1 件: `{at, title, body, push: {mode: "FCM"|"MOCK", id}}`。FCM の送信失敗は 502。

## 認証

| 項目 | 値 |
|---|---|
| OTP | 6 桁、15 分有効、1 回限り、5 回失敗で無効、再送は 60 秒に 1 回 |
| OTP セッション | 15 分 |
| パスキーセッション | 400 日（パスキーを削除すると即無効） |
| 起動時の OTP 送信 | パスキーが 1 件も無いときだけ |
| メール不可時 | SMTP 未設定・形式不正・送信失敗のときは OTP をログに出す。`SMTP_URL` の値はログに出さない |

セッション Cookie:

- 名前 `sid`。値は `base64url(JSON) + "." + base64url(HMAC-SHA256(sessionSecret, base64url(JSON)))`。
- JSON は `{kind: "otp"|"passkey", cred?: <パスキー ID>, exp: <UNIX ミリ秒>}`。
- 属性は `HttpOnly; SameSite=Strict; Path=<設置パス>/; Max-Age=<秒>`。`APP_ORIGIN` が https のときは `Secure` も付ける。

パスキー（WebAuthn）:

- RP ID は `APP_ORIGIN` のホスト名、RP 名は `fcm-notify`。
- 登録は `residentKey: required`、`userVerification: preferred`、`attestation: none`。登録済みのものは `excludeCredentials` に入れる。
- 認証は `allowCredentials` を空にする（ユーザー名なしのログイン）。
- チャレンジは 5 分保持し（PHP / Python はファイル、Java はメモリ）、1 回使うと消す。
- 実装: PHP は lbuchs/webauthn、Python は自前の検証（ES256 / RS256、`ecdsa` と `rsa`）、Java は Yubico webauthn-server-core。いずれも clientData の `origin` は `APP_ORIGIN` と完全一致を要求する。

認証状態ファイル `DATA_DIR/auth-state.json`:

- `sessionSecret`、`userId`、`passkeys[]` を保存する。
- 公開鍵の形式はライブラリごとに違うため、volume はバックエンドごとに分ける。
