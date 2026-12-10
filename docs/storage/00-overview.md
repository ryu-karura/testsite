# ストレージ検証 — 全体概要

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 目的

- S3 互換ストレージ **RustFS** を Docker で起動する。
- 以下のプロトコルで **アップロード / ダウンロード / 削除** を検証する。
  - HTTPS（S3 API over TLS）
  - FTP
  - FTPS（Explicit TLS）
  - SFTP
- プロトコルが対応していれば **バケット作成** と **バケット内フォルダ作成** も検証する。
- 検証クライアントは **Java テストアプリ** とし、RustFS とは **別コンテナ** で動かす。

## 2. 構成図

```mermaid
flowchart LR
  subgraph net["docker network: storage-net"]
    APP["java-test-app<br/>(Java 21)"]
    PROXY["tls-proxy<br/>(HTTPS 終端)"]
    GW["protocol-gateway<br/>(FTP/FTPS/SFTP)"]
    RFS["rustfs<br/>S3 API :9000<br/>Console :9001"]
    VOL[("rustfs-data<br/>volume")]
  end
  APP -- "HTTPS S3 API :443" --> PROXY --> RFS
  APP -- "FTP/FTPS :21<br/>PASV 30000-30009" --> GW
  APP -- "SFTP :22" --> GW
  GW -- "S3 API (内部 HTTP)" --> RFS
  RFS --- VOL
```

> [!WARNING]
> 🟡 **あとで設計** — HTTPS 終端方式: `🟡［TBD: 例 RustFS 自身の TLS 機能 / Caddy 前段 のどちらか］`
> 現状は「tls-proxy（Caddy）前段」で記載。RustFS 単体 TLS で足りるなら tls-proxy を削除する。

> [!NOTE]
> 🔵 **要検証** — RustFS が FTP/FTPS/SFTP をネイティブ提供するか: `🔵［要検証: 使用バージョン ＿＿＿ のドキュメント・起動オプションで確認］`
> ネイティブ対応していれば protocol-gateway は不要。未対応前提で **rclone serve** によるゲートウェイを設計する（[02](02-protocol-gateway.md)）。

## 3. 機能対応マトリクス（設計目標）

| 操作 | HTTPS (S3) | FTP | FTPS | SFTP |
|---|---|---|---|---|
| アップロード | ○ PutObject | ○ STOR | ○ STOR | ○ put |
| ダウンロード | ○ GetObject | ○ RETR | ○ RETR | ○ get |
| 削除 | ○ DeleteObject | ○ DELE | ○ DELE | ○ rm |
| バケット作成 | ○ CreateBucket | △ ルートで MKD | △ ルートで MKD | △ ルートで mkdir |
| フォルダ作成 | △ `prefix/` の 0 byte オブジェクト | △ MKD | △ MKD | △ mkdir |
| 一覧 | ○ ListObjectsV2 | ○ LIST/MLSD | ○ LIST/MLSD | ○ ls |

○: 対応 / △: ゲートウェイ実装依存・🔵要検証 / ×: 非対応

> [!CAUTION]
> 🔴 **重要** — S3 には「フォルダ」の実体がない。フォルダはキー接頭辞（`dir/`）で表現する。
> 空フォルダを残すにはディレクトリマーカー（末尾 `/` の 0 byte オブジェクト）が必要。
> ゲートウェイ側の設定 `🔴［重要: 例 rclone --s3-directory-markers ］` を忘れると、FTP/SFTP で作った空フォルダが消える。

## 4. ディレクトリ構成（予定）

```
storage-test/
├── compose.yaml
├── .env.example            # 認証情報テンプレート（.env は Git 管理外）
├── certs/                  # 自己署名証明書（生成スクリプトで作成、Git 管理外）
│   └── gen-certs.sh
├── rustfs/                 # RustFS 設定
├── gateway/                # rclone 設定・起動スクリプト
├── proxy/Caddyfile
└── java-test-app/
    ├── Dockerfile
    ├── build.gradle.kts
    └── src/...
```

## 5. ポート一覧

| サービス | コンテナ内 | ホスト公開 | 用途 |
|---|---|---|---|
| rustfs | 9000 | `🟡［TBD: 例 9000 ］` | S3 API（内部 HTTP） |
| rustfs | 9001 | `🟡［TBD: 例 9001 ］` | Web コンソール |
| tls-proxy | 443 | `🟡［TBD: 例 9443 ］` | S3 API over HTTPS |
| gateway | 21 | `🟡［TBD: 例 2121 ］` | FTP / FTPS(Explicit) |
| gateway | 30000-30009 | 同番号 | FTP パッシブポート |
| gateway | 22 | `🟡［TBD: 例 2222 ］` | SFTP |

> [!CAUTION]
> 🔴 **重要** — FTP パッシブモードはデータ接続ポート範囲と **広告 IP** をコンテナ外から到達可能な値にする必要がある。
> 広告 IP: `🔴［重要: 例 コンテナ間通信のみなら gateway のサービス名解決IP / ホストから使うなら 127.0.0.1 ］`

## 6. 検証の進め方

1. RustFS 単体起動 → Console でバケット作成できることを確認
2. HTTPS 経由の S3 API を Java アプリで検証
3. ゲートウェイ追加 → FTP → FTPS → SFTP の順に検証
4. 結果を `🟡［TBD: 例 storage-test/results/YYYYMMDD.md ］` に記録
