# ストレージ検証 — 全体概要

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 目的

- S3 互換ストレージ **RustFS** を Docker で起動する。
- 以下のプロトコルで **アップロード / ダウンロード / 削除** を検証する。
  - HTTPS（S3 API over TLS）
  - FTP
  - FTPS（Explicit TLS）
  - SFTP
- プロトコルが対応していれば **バケット作成** と **バケット内フォルダ作成** も検証する。
- 検証クライアントは **Java テストアプリ** とし、RustFS とは **別の Docker（別 compose プロジェクト）** で動かす。

> [!NOTE]
> ✅ **検証済（2026-12-10, RustFS 1.0.7）** — 実機検証の結果は [04 検証結果](04-verification-results.md) を参照。
> 主な結論: **FTP / FTPS / HTTPS は RustFS ネイティブで提供可能**。**SFTP は公式イメージに非搭載**のため rclone ゲートウェイで提供。

## 2. 構成図（検証済み構成）

```mermaid
flowchart LR
  subgraph app["compose: storage-test-app"]
    APP["java-test-app<br/>(Java 21)"]
  end
  subgraph st["compose: storage-test（network: storage-net）"]
    RFS["rustfs 1.0.7<br/>S3 API HTTPS :9000<br/>Console HTTPS :9001<br/>FTP :2121 / FTPS :2990"]
    GW["gw-sftp<br/>rclone serve sftp :2022"]
    VOL[("rustfs-data")]
  end
  APP -- "HTTPS (S3 API)" --> RFS
  APP -- "FTP / FTPS<br/>PASV 30000-30019" --> RFS
  APP -- "SFTP" --> GW
  GW -- "HTTPS (S3 API)" --> RFS
  RFS --- VOL
```

- HTTPS 終端: **RustFS ネイティブ TLS**（`RUSTFS_TLS_PATH`）を採用。前段プロキシ（Caddy）は不要になった。
- java-test-app は別 compose プロジェクトから外部ネットワーク `storage-net` に参加する。

## 3. 機能対応マトリクス（✅ 実機検証結果）

| 操作 | HTTPS (S3) | FTP（RustFS） | FTPS（RustFS） | SFTP（rclone） |
|---|---|---|---|---|
| アップロード | ✅ PutObject | ✅ STOR | ✅ STOR | ✅ put |
| ダウンロード | ✅ GetObject | ✅ RETR | ✅ RETR | ✅ get |
| 削除 | ✅ DeleteObject | ✅ DELE | ✅ DELE | ✅ rm |
| バケット作成 | ✅ CreateBucket | ✅ ルートで MKD | ✅ ルートで MKD | ✅ ルートで mkdir |
| バケット削除 | ✅ DeleteBucket | ✅ ルートで RMD（空のとき） | ✅ 同左 | 未検証 |
| 空フォルダ作成 | ✅ `dir/` 0 byte | ❌ 257 応答だが実体なし | ❌ 同左 | ✅ `dir/` マーカー作成 |
| ファイル配下のフォルダ | ✅ キー接頭辞 | ✅ キー接頭辞として自動 | ✅ 同左 | ✅ マーカーも作成 |
| 日本語ファイル名 | ✅ | ✅（UTF-8） | ✅ | ✅ |
| 100MB ファイル | ✅ | ✅ | ✅ | ✅（約 5.7 秒） |
| 他プロトコルで作成したもの参照 | — | ✅ | ✅ | ✅（`--dir-cache-time=0s` 必須） |

> [!CAUTION]
> 🔴 **重要** — S3 には「フォルダ」の実体がない。フォルダはキー接頭辞（`dir/`）で表現する。
> - RustFS ネイティブ FTP/FTPS の `MKD`（バケット配下）は **成功応答（257）を返すが何も作らない**。中のファイルを全部消すとフォルダも消える。
> - 空フォルダを残す必要がある場合は **S3 API でマーカー（`dir/` の 0 byte オブジェクト）を作る** か、SFTP（rclone, `directory_markers=true`）を使う。
> - S3 で作ったマーカーは FTP/FTPS からフォルダとして見える（✅確認済）。

## 4. ディレクトリ構成（実装済み）

```
storage-test/
├── compose.yaml              # rustfs + gw-sftp
├── .env.example              # 認証情報テンプレート（.env は Git 管理外）
├── certs/gen-certs.sh        # 自己署名 CA・サーバ証明書・Java truststore 生成
├── gateway/gen-hostkey.sh    # SFTP ホスト鍵（ECDSA P-256）生成
└── java-test-app/            # 別 compose プロジェクト
    ├── compose.yaml          # network storage-net を external で参照
    ├── Dockerfile            # マルチステージ（Maven → JRE）
    ├── pom.xml
    └── src/main/java/com/example/storagetest/...
```

## 5. ポート一覧（ホスト公開は 127.0.0.1 のみ）

| サービス | ポート | 用途 |
|---|---|---|
| rustfs | 9000 | S3 API（HTTPS） |
| rustfs | 9001 | Web コンソール（HTTPS） |
| rustfs | 2121 | FTP（平文） |
| rustfs | 2990 | FTPS（Explicit TLS。平文ログインは 534 で拒否） |
| rustfs | 30000-30009 | FTP パッシブポート |
| rustfs | 30010-30019 | FTPS パッシブポート |
| gw-sftp | 2022 | SFTP |

> [!CAUTION]
> 🔴 **重要** — `RUSTFS_FTP(S)_EXTERNAL_IP` を **空文字で設定すると PASV が `425 Could not resolve DNS address ''` で全滅**する（✅確認済）。
> - docker ネットワーク内のクライアントのみ: **変数自体を設定しない**（検証済み構成）。
> - ホストや外部から PASV で使う場合: `🔴［重要: 例 RUSTFS_FTP_EXTERNAL_IP=127.0.0.1 ］` を設定。ただし設定するとコンテナ内クライアントが PASV で繋がらなくなる可能性あり `🔵［要検証］`
> - curl 等 EPSV を使うクライアントは影響を受けない（EPSV は IP を含まないため）。

## 6. 起動・実行手順

```bash
cd storage-test
cp .env.example .env              # 値を変更
./certs/gen-certs.sh              # CA / サーバ証明書 / truststore.p12
./gateway/gen-hostkey.sh          # SFTP ホスト鍵
docker compose up -d              # rustfs + gw-sftp
# Console: https://localhost:9001

cd java-test-app
docker compose build
set -a; . ../.env; set +a
docker compose run --rm java-test-app
#  初回は SFTP が「SFTP_HOST_KEY_FINGERPRINT 未設定のため接続拒否。サーバ鍵: SHA256:...」と出る
#  → その値を ../.env の SFTP_HOST_KEY_FINGERPRINT に設定して再実行
```

結果は `storage-test/results/result-*.md` に出力される（Git 管理外）。

## 7. 設計書

- [01 RustFS 起動環境設計](01-rustfs-environment.md)
- [02 プロトコル設計（FTP/FTPS/SFTP）](02-protocol-gateway.md)
- [03 Java テストアプリ設計](03-java-test-app.md)
- [04 検証結果](04-verification-results.md)
