# 01 RustFS 起動環境設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 概要

- RustFS: Rust 製の S3 互換オブジェクトストレージ。
- Docker Compose で単一ノード構成（検証用途のため分散構成は対象外）。
- 実装: [`storage-test/compose.yaml`](../../storage-test/compose.yaml)

## 2. コンテナ定義

| 項目 | 値 |
|---|---|
| イメージ | `rustfs/rustfs:1.0.7`（✅ 2026-11-26 ビルド、`.env` の `RUSTFS_TAG` で固定） |
| 実行ユーザ | `rustfs`（uid/gid 10001）※マウントするファイルは 10001 が読める権限にする |
| サービス名 | `rustfs` |
| データ | named volume `rustfs-data` → `/data` |
| ログ | 既定で `/logs`（`RUSTFS_OBS_LOG_DIRECTORY`）。`docker logs` には起動行しか出ない |
| ヘルスチェック | `GET /health/ready`（✅ イメージに curl 同梱） |

> [!CAUTION]
> 🔴 **重要** — イメージタグは `latest` のまま運用しない。検証は **1.0.7** で実施。タグを上げる際は [04 検証結果](04-verification-results.md) のシナリオを再実行する。

### 2.1 環境変数（✅ `rustfs server --help` とバイナリで確認）

| 変数 | 設定値 | 説明 |
|---|---|---|
| `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY` | `.env` | ルート資格情報。`*_FILE` 版もあり（Docker secrets 用） |
| `RUSTFS_VOLUMES` | `/data` | データディレクトリ |
| `RUSTFS_ADDRESS` | `:9000` | S3 API |
| `RUSTFS_CONSOLE_ENABLE` / `RUSTFS_CONSOLE_ADDRESS` | `true` / `:9001` | Web コンソール |
| `RUSTFS_TLS_PATH` | `/certs` | S3 API とコンソールを HTTPS 化 |
| `RUSTFS_SERVER_DOMAINS` | 未設定 | 未設定時は **path-style のみ** 対応 |
| `RUSTFS_FTP_ENABLE` / `_ADDRESS` / `_PASSIVE_PORTS` / `_EXTERNAL_IP` | 有効 / `0.0.0.0:2121` / `30000-30009` / **未設定** | 平文 FTP |
| `RUSTFS_FTPS_ENABLE` / `_ADDRESS` / `_TLS_ENABLED` / `_CERTS_DIR` / `_PASSIVE_PORTS` / `_EXTERNAL_IP` | 有効 / `0.0.0.0:2990` / `true` / `/certs` / `30010-30019` / **未設定** | FTPS |
| `RUSTFS_WEBDAV_ENABLE` 他 | 未使用 | WebDAV も提供可能（今回の検証対象外: `🟡［TBD: 検証対象に加えるか］`） |

> [!CAUTION]
> 🔴 **重要**
> - デフォルト資格情報 `rustfsadmin` のままだと起動時に WARNING が出る（起動はする）。必ず変更する。
> - `RUSTFS_*_EXTERNAL_IP` を空文字で渡すと FTP の PASV が壊れる（`425 Could not resolve DNS address ''`）。不要なら **キーごと書かない**。

## 3. 認証情報

| 用途 | 値 | 備考 |
|---|---|---|
| ルート | `.env` の `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY` | |
| FTP / FTPS ログイン | **S3 のアクセスキー / シークレットキー** | ✅ RustFS の IAM で認証（一時クレデンシャルは拒否される） |
| テスト用ユーザ | `🟡［TBD: 例 testuser + 最小権限ポリシー。RustFS Console → IAM で作成］` | 現状はルートで検証 |

> [!CAUTION]
> 🔴 **重要**
> - `.env` は Git 管理外。リポジトリには `.env.example`（ダミー値）のみ。
> - 平文 FTP は **S3 シークレットキーが平文で流れる**。ポートは `127.0.0.1` バインド・docker 内部限定とする。

## 4. HTTPS（S3 API over TLS）

### 4.1 方式（✅ 決定）

**RustFS ネイティブ TLS を採用**。前段プロキシ（Caddy）案は不要になった。

- `RUSTFS_TLS_PATH` のディレクトリに `rustfs_cert.pem` / `rustfs_key.pem` を置く（✅ `rustfs tls inspect` で認識を確認）。
- 同じディレクトリを FTPS（`RUSTFS_FTPS_CERTS_DIR`）でも使用。

### 4.2 証明書

- 生成: [`storage-test/certs/gen-certs.sh`](../../storage-test/certs/gen-certs.sh)（openssl + keytool）
  - `ca.crt` / `ca.key`: 自己署名 CA
  - `rustfs_cert.pem` / `rustfs_key.pem`: サーバ証明書
  - `truststore.p12`: Java 用（パスワード `changeit`）
- SAN 既定値: `DNS:rustfs, DNS:localhost, DNS:gw-sftp, IP:127.0.0.1`（`CERT_SAN` 環境変数で変更可）

> [!CAUTION]
> 🔴 **重要** — クライアントはホスト名検証を行う（Java の FTPS も `setEndpointCheckingEnabled(true)`）。接続先ホスト名が SAN にないと失敗する。
> 全信頼 TrustManager による回避は **禁止**。`truststore.p12` を使う。

## 5. バケット・パス方針

| 項目 | 値 |
|---|---|
| アドレッシング | **path-style**（`https://rustfs:9000/bucket/key`） |
| テスト用バケット名 | `it-{protocol}-{yyyyMMddHHmmss}`（Java アプリが自動作成・自動削除） |
| 命名規則 | S3 準拠（小文字英数字・ハイフン、3〜63 文字） |

> [!CAUTION]
> 🔴 **重要** — `RUSTFS_SERVER_DOMAINS` 未設定のため virtual-hosted style は使えない。AWS SDK は `forcePathStyle(true)` 必須。

## 6. 起動・停止

```bash
cd storage-test
docker compose up -d
docker compose ps          # rustfs が (healthy) になること
docker compose down        # データ保持
docker compose down -v     # データ削除（取消不可）
```

## 7. 未決事項

- 🟡 データ永続化先: `🟡［TBD: 例 named volume のまま ］`
- 🟡 バージョニング・オブジェクトロックの検証: `🟡［TBD: 例 対象外 ］`
- 🟡 最小権限ユーザでの FTP/FTPS 認証確認: `🟡［TBD］`
- 🔵 FTPS のマルチパート上限（バイナリ内に「10000 parts」の記述あり）に達するファイルサイズ: `🔵［要検証］`
