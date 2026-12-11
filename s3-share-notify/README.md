# s3-share-notify（S3 共有リンク通知）

管理画面でファイルをアップロードすると、S3（RustFS）に保存し、**期限付き署名 URL（presigned URL）** を作って **FCM トピック** へプッシュ配信する最小アプリ。

- FCM のサービスアカウントが未設定なら **MOCK モード**（送信せず、配信履歴にだけ記録）で動くので、Firebase なしでもすぐ試せる。
- GitHub Codespaces では、起動時に Docker（docker-in-docker）で自動起動する。

## 構成

```
ブラウザ ──:8090──> app (Node.js / Express)
                     ├─ /            管理画面（アップロード・配信・履歴）  [Basic 認証]
                     ├─ /api/share, /api/history, /api/status            [Basic 認証]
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
4. 管理画面はユーザー `admin`、パスワードは `s3-share-notify/.env` の `ADMIN_PASS`（初回起動時にランダム生成）でログインする。

外部公開の範囲:

| パス | 認証 | 用途 |
|---|---|---|
| `/`, `/app.js`, `/api/share`, `/api/history`, `/api/status` | Basic 認証 | 管理画面（アップロード・配信） |
| `/s3/*` | なし（署名 URL で保護） | ダウンロード。期限切れ・改ざんは 403 |
| `/subscribe.html`, `/config.js`, `/firebase-messaging-sw.js`, `/api/subscribe`, `/style.css` | なし | 通知の受信 |

- Private のままにしたい場合は `.env` で `SHARE_PUBLIC=false` にする。
- Public 化に失敗した場合（組織のポリシーで Public ポートが禁止されている場合など）はメッセージが出る。「ポート」タブで 8090 を右クリック → ポートの表示範囲 → Public で手動変更する。

> [!CAUTION]
> Public にすると URL を知っている人は誰でもアクセスできる。`ADMIN_PASS` は推測されにくい値にし、共有しないこと。Codespace を停止すると公開も止まる。

### ローカル

```bash
cd s3-share-notify
bash scripts/start.sh          # .env が無ければ .env.example からコピーして起動
# 管理画面: http://localhost:8090/（admin / .env の ADMIN_PASS）
docker compose down            # 停止（データも消す場合は down -v）
```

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

- 管理画面の認証は Basic 認証 1 ユーザーのみ（通信は Codespaces の HTTPS で保護。ローカルは 127.0.0.1 にのみバインド）。
- `/api/subscribe` は認証なしのため、誰でも任意のトークンをトピックに登録できる。
- 配信履歴はメモリにのみ保持する（再起動で消える）。アップロード上限は 100 MB。
- 署名 URL の有効期限は最大 7 日（SigV4 の上限）。

## 検証結果（2026-12-11、ローカル Docker、RustFS 1.0.7、MOCK モード）

- ✅ 起動時にバケットを自動作成
- ✅ アップロード → 署名 URL を発行 → `/s3/` 経由でダウンロードできる（日本語ファイル名は Content-Disposition で復元）
- ✅ 署名パラメータを改ざんすると 403、PUT は 405
- ✅ 有効期限（1 分）を過ぎると 403
- ✅ 管理系パスは認証なし・誤パスワードで 401、公開系パスと `/s3/` ダウンロードは認証なしで 200
- 実際の FCM 送信・受信と Codespaces 上での起動・Public 化は未検証（Firebase プロジェクトの準備後に確認する）
