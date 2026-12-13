# s3-share-notify（S3 共有リンク通知）

管理画面でファイルをアップロードすると、S3（RustFS）に保存し、**期限付き署名 URL（presigned URL）** を作って **FCM トピック** へプッシュ配信する最小アプリ。

- FCM のサービスアカウントが未設定なら **MOCK モード**（送信せず、配信履歴にだけ記録）で動くので、Firebase なしでもすぐ試せる。
- GitHub Codespaces では、起動時に Docker（docker-in-docker）で自動起動する。

## 構成

構成図: [docs/s3-share-notify/00-architecture.html](../docs/s3-share-notify/00-architecture.html)（ブラウザで開く）

```
ブラウザ ──:8090──> app (Node.js / Express)
                     ├─ /            管理画面（アップロード・配信・履歴・パスキー管理）[要ログイン]
                     ├─ /api/share, /api/history, /api/status, /auth/session ほか    [要ログイン]
                     ├─ /login.html, /auth/otp/*, /auth/passkey/login/*  ログイン      [公開]
                     ├─ /subscribe.html, /api/subscribe  受信ページ（Firebase 設定時のみ有効）[公開]
                     └─ /s3/*  ───> rustfs:9000（GET/HEAD のみ中継）
                     └─ FCM 送信（firebase-admin、トピック宛）
rustfs (S3 互換, 内部のみ。Console は 127.0.0.1:9101)
```

署名 URL は内部ホスト `rustfs:9000` で作成し、ブラウザには `<サイトの origin>/s3/...` に置き換えて渡す。
app は `Host: rustfs:9000` のまま中継するため、**署名と有効期限の検証は RustFS 自身が行う**（期限切れ・改ざんは 403）。
公開するポートが 1 つで済むので、ローカルでも Codespaces の転送 URL でも同じ動作になる。

## 起動

### GitHub Codespaces

1. リポジトリで **Code → Codespaces → ︙ → New with options**、Dev container configuration で **s3-share-notify** を選んで作成する。
2. 起動すると `scripts/start.sh` が自動実行され、`docker compose up -d --build` で起動する。
3. 起動スクリプトが `gh codespace ports visibility 8090:public` でポート 8090 を **外部公開（Public）** にし、URL を表示する（`https://<codespace名>-8090.app.github.dev/`）。
4. 管理画面へのログインは下記「管理画面の認証」を参照。既定では、起動時に GitHub アカウント所有者へワンタイムパスワードがメールで届く。

外部公開の範囲:

| パス | 認証 | 用途 |
|---|---|---|
| `/`, `/app.js`, `/api/*`, `/auth/session`, `/auth/passkey/register/*`, `/auth/passkeys/*` | 要ログイン | 管理画面（アップロード・配信・パスキー管理） |
| `/login.html`, `/login.js`, `/vendor/*`, `/auth/info`, `/auth/otp/*`, `/auth/passkey/login/*`, `/auth/logout` | なし | ログイン |
| `/s3/*` | なし（署名 URL で保護） | ダウンロード。期限切れ・改ざんは 403 |
| `/subscribe.html`, `/config.js`, `/firebase-messaging-sw.js`, `/api/subscribe`, `/style.css` | なし | 通知の受信 |

- Private のままにしたい場合は `.env` で `SHARE_PUBLIC=false` にする。
- Public 化に失敗した場合（組織のポリシーで Public ポートが禁止されている場合など）はメッセージが出る。「ポート」タブで 8090 を右クリック → ポートの表示範囲 → Public で手動変更する。

> [!CAUTION]
> Public にすると URL を知っている人は誰でもアクセスできる。ワンタイムパスワードのメールや `ADMIN_PASS` は共有しないこと。Codespace を停止すると公開も止まる。

### ローカル

```bash
cd s3-share-notify
bash scripts/start.sh          # .env が無ければ .env.example からコピーして起動
# 管理画面: http://localhost:8090/
#   ADMIN_PASS が空 → ワンタイムパスワード（SMTP 未設定なら docker compose logs app に出る）
docker compose down            # 停止（データも消す場合は down -v）
```

## 管理画面の認証

`ADMIN_PASS` の有無でモードが変わる。

| `ADMIN_PASS` | 方式 |
|---|---|
| 空（既定） | **ワンタイムパスワード（メール）＋パスキー** |
| 設定あり | Basic 認証（ユーザー `ADMIN_USER`、既定 `admin`）。以下の仕組みは使わない |

### ワンタイムパスワード＋パスキーの流れ

1. 起動時、**パスキーが未登録なら** 6 桁のワンタイムパスワード（OTP）を GitHub アカウント所有者へメール送信する。
   - OTP は **15 分有効・1 回限り**。5 回間違えると無効になる。
   - ログイン画面の「ワンタイムパスワードを再送」で再発行できる（60 秒に 1 回まで。宛先は常に所有者）。
2. `/login.html` で OTP を入力してログインする。**OTP でのログインは 15 分で切れる**。
3. ログイン中に管理画面の「パスキーを登録」でパスキー（端末の生体認証やセキュリティキー）を登録する。
   - 登録した時点で、パスキーのログインに切り替わる。
4. 以降はログイン画面の「パスキーでログイン」を使う。**パスキーでのログインは永続**（Cookie 400 日。ブラウザの上限）。
   - パスキーとセッション署名鍵は Docker volume `app-data` に保存されるので、コンテナの再作成や Codespace の停止・再開後も有効。
   - 管理画面でパスキーを削除すると、そのパスキーのログインも即時無効になる。
   - パスキー登録済みの場合、起動時に OTP メールは送らない（必要ならログイン画面から再送）。

### メール送信の設定

Codespaces secrets（ローカルは `.env`）に設定する。

| 変数 | 内容 |
|---|---|
| `SMTP_URL` | SMTP の接続 URL。例: Gmail のアプリパスワードなら `smtps://user%40gmail.com:アプリパスワード@smtp.gmail.com:465`（`@` は `%40` にする） |
| `MAIL_FROM` | 送信元（例: `s3-share-notify <you@gmail.com>`）。Gmail では SMTP のアカウントと同じアドレスにする |
| `ADMIN_EMAIL` | 宛先。未設定なら GitHub プロフィールの**公開**メールアドレス（Codespaces で `gh api user` から取得） |

- GitHub のメールアドレスを非公開にしている場合は自動取得できない（Codespaces のトークンには `user:email` 権限がない）。その場合は `ADMIN_EMAIL` を登録する。
- `SMTP_URL` か宛先が無い場合、OTP はメールせず**コンテナログにのみ出力**する（`docker compose logs app`）。
- `SMTP_URL` は起動時に形式を検査する。不正な場合（例: `@smtp.gmail.com:465` が無い、ユーザー名の `@` を `%40` にしていない）はエラーをログに出し、OTP をログ出力に切り替える。値（パスワード）はログに出さない。
- 送信に失敗した場合（認証エラー・接続不可など。15 秒でタイムアウト）も、エラー内容と OTP をログに出す。

> [!NOTE]
> パスキーは origin（`APP_ORIGIN`）のホスト名に紐づく。Codespaces では `https://<codespace名>-8090.app.github.dev` になるため、**Codespace を作り直すとホスト名が変わり、登録したパスキーは使えなくなる**（その場合は OTP でログインして登録し直す）。ローカル（`localhost`）で登録したパスキーも Codespaces では使えない。

## 実際に FCM 送信する場合（任意）

次の 3 つを設定する。Codespaces では **Codespaces secrets**（リポジトリまたはユーザー単位）に登録すると環境変数として渡る。ローカルでは `.env` に書く。

| 変数 | 内容 | 用途 |
|---|---|---|
| `FCM_SERVICE_ACCOUNT_JSON` | サービスアカウント鍵 JSON（1 行） | FCM 送信・トピック購読。設定すると MOCK が解除される |
| `FIREBASE_WEB_CONFIG` | Firebase Web アプリ設定 JSON（1 行） | 受信ページ |
| `FCM_VAPID_KEY` | Web Push 証明書の公開鍵 | 受信ページ |

> [!CAUTION]
> サービスアカウント鍵はプロジェクトの管理者権限に相当する。`.env` は Git 管理外（ルートの `.gitignore`）。リポジトリにはコミットしないこと。

受信手順: `/subscribe.html` →「通知を受け取る」で通知を許可し、トークンをトピック（既定 `share`）に登録する → 管理画面から配信すると通知が届き、クリックするとダウンロードリンクが開く。

- Web Push には HTTPS が必要。Codespaces の転送 URL（https）なら動く。ローカルでは `http://localhost` も secure context 扱いになる。
- `webpush.fcmOptions.link` は HTTPS の URL しか受け付けないため、http で動かしている場合はリンクを付けず、`data.url` にだけ入れる。

## 制限（検証用の割り切り）

- 管理者は 1 人（GitHub アカウント所有者）を想定。パスキーは複数登録できるが、すべて同じ管理者として扱う。
- `/auth/otp/send` は未ログインでも呼べる（宛先は所有者固定、60 秒に 1 回まで）。
- `/api/subscribe` は認証なしのため、誰でも任意のトークンをトピックに登録できる。
- 配信履歴はメモリにのみ保持する（再起動で消える）。アップロード上限は 100 MB。
- 署名 URL の有効期限は最大 7 日（SigV4 の上限）。

## 検証結果（2026-12-11、ローカル Docker、RustFS 1.0.7、MOCK モード）

- ✅ 起動時にバケットを自動作成
- ✅ アップロード → 署名 URL を発行 → `/s3/` 経由でダウンロードできる（日本語ファイル名は Content-Disposition で復元）
- ✅ 署名パラメータを改ざんすると 403、PUT は 405
- ✅ 有効期限（1 分）を過ぎると 403
- ✅ 管理系パスは認証なし・誤パスワードで 401、公開系パスと `/s3/` ダウンロードは認証なしで 200
- ✅ 認証（OTP＋パスキー）: Mailpit（テスト用 SMTP）と Playwright の仮想認証器で E2E を実行し、次を確認した
  - 未ログインでは管理画面がログイン画面へリダイレクトし、API は 401
  - OTP がメールで届く。再送は 60 秒制限。誤った OTP は拒否。正しい OTP で 15 分のセッションになる。同じ OTP は 2 回目以降 401
  - パスキーを登録すると 400 日のセッションになり、ログアウト後はパスキーでログインできる
  - コンテナを再作成してもパスキーのセッションは有効。パスキー登録済みなら起動時に OTP メールは送られない
  - パスキーを削除すると、そのパスキーのセッションも無効になる
  - SMTP 未設定時は OTP がログに出る。`ADMIN_PASS` を設定すると Basic 認証になる
- 実際の FCM 送信・受信、Codespaces 上での起動・Public 化・GitHub 公開メールの取得・実メール（Gmail など）の送信は未検証
