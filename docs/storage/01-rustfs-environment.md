# 01 RustFS 起動環境設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 概要

- RustFS: Rust 製の S3 互換オブジェクトストレージ。
- Docker Compose で単一ノード構成（検証用途のため分散構成は対象外）。

## 2. コンテナ定義

| 項目 | 値 |
|---|---|
| イメージ | `rustfs/rustfs:🟡［TBD: 例 latest → 検証開始時点のタグに固定 ］` |
| サービス名 | `rustfs` |
| データ | named volume `rustfs-data` → `/data` |
| ネットワーク | `storage-net` |
| 再起動 | `unless-stopped` |

> [!CAUTION]
> 🔴 **重要** — イメージタグは `latest` のまま運用しない。再現性確保のため検証開始時のタグ `🔴［重要: 例 1.0.0-alpha.xx ］` に固定する。

### compose.yaml（抜粋・案）

```yaml
services:
  rustfs:
    image: rustfs/rustfs:${RUSTFS_TAG}        # 🟡 TBD: タグ固定
    container_name: rustfs
    environment:
      RUSTFS_ACCESS_KEY: ${RUSTFS_ACCESS_KEY} # 🔴 .env で管理
      RUSTFS_SECRET_KEY: ${RUSTFS_SECRET_KEY} # 🔴 .env で管理
      RUSTFS_VOLUMES: /data
      RUSTFS_ADDRESS: ":9000"
      RUSTFS_CONSOLE_ENABLE: "true"
      # 🔵 要検証: 環境変数名は使用バージョンのドキュメントで確認
    ports:
      - "9000:9000"
      - "9001:9001"
    volumes:
      - rustfs-data:/data
    healthcheck:
      test: ["CMD", "sh", "-c", "🟡 TBD: 例 curl -f http://localhost:9000/health"]
      interval: 10s
      retries: 5
    networks: [storage-net]

volumes:
  rustfs-data:

networks:
  storage-net:
```

> [!NOTE]
> 🔵 **要検証** — 環境変数名（`RUSTFS_ACCESS_KEY` 等）、ヘルスチェックのエンドポイント: `🔵［要検証: 公式 README / docker-compose 例で確認］`

## 3. 認証情報

| 変数 | 例 | 区分 |
|---|---|---|
| `RUSTFS_ACCESS_KEY` | `🔴［重要: 例 rustfsadmin ］` | 管理者キー |
| `RUSTFS_SECRET_KEY` | `🔴［重要: 例 rustfsadmin-change-me ］` | 管理者シークレット |
| テスト用ユーザ | `🟡［TBD: 例 testuser / 最小権限ポリシー ］` | Java アプリ・ゲートウェイ用 |

> [!CAUTION]
> 🔴 **重要**
> - `.env` は `.gitignore` 対象。リポジトリには `.env.example`（ダミー値）のみ置く。
> - ゲートウェイ・Java アプリには管理者キーではなく **専用ユーザ** を払い出す方針。専用ユーザ作成手順: `🟡［TBD: 例 RustFS Console → IAM → Users ］`

## 4. HTTPS（S3 API over TLS）

### 方式比較

| 方式 | 内容 | 長所 | 短所 |
|---|---|---|---|
| A. RustFS ネイティブ TLS | 証明書を RustFS にマウント | 構成が単純 | 🔵 対応・設定方法を要検証 |
| B. Caddy 前段（採用案） | Caddy が 443 で TLS 終端 → rustfs:9000 | 実績多・証明書管理が容易 | コンテナが 1 つ増える |

採用: `🟡［TBD: 例 B（A が使えれば A に切替）］`

### 証明書

- 検証用は自己署名 CA を作成し、サーバ証明書を発行する。
- SAN: `🔴［重要: 例 DNS:rustfs.local, DNS:tls-proxy, DNS:localhost, IP:127.0.0.1 ］`
- 生成スクリプト: `storage-test/certs/gen-certs.sh`（openssl）

> [!CAUTION]
> 🔴 **重要** — Java クライアントはホスト名検証を行う。接続先ホスト名（例: `tls-proxy`）が SAN に含まれていないと `SSLPeerUnverifiedException` になる。
> 検証を無効化する実装（全信頼 TrustManager）は **禁止**。CA を truststore に登録する。

### Caddyfile（案）

```
https://tls-proxy:443 {
    tls /certs/server.crt /certs/server.key
    reverse_proxy rustfs:9000
}
```

> [!WARNING]
> 🟡 **あとで設計** — S3 署名(SigV4)は Host ヘッダを含む。プロキシで Host を書き換えると署名不一致になる。
> Host 透過設定: `🟡［TBD: 例 Caddy は既定で Host を透過。header_up 設定は入れない ］`

## 5. バケット・パス方針

| 項目 | 値 |
|---|---|
| アドレッシング | **path-style**（`https://host/bucket/key`） |
| テスト用バケット名 | `🟡［TBD: 例 test-bucket, test-ftp, test-sftp ］` |
| バケット命名規則 | S3 準拠（小文字英数字・ハイフン、3〜63 文字） |

> [!CAUTION]
> 🔴 **重要** — virtual-hosted style（`bucket.host`）は自己署名証明書・DNS と相性が悪い。クライアントは必ず path-style 指定（`forcePathStyle(true)`）。

## 6. 起動・停止手順（案）

```bash
cd storage-test
cp .env.example .env    # 値を編集
./certs/gen-certs.sh
docker compose up -d rustfs tls-proxy
docker compose ps
# Console: http://localhost:9001
docker compose down      # データ保持
docker compose down -v   # データ削除（注意）
```

## 7. 未決事項

- 🟡 データ永続化先を named volume にするか bind mount にするか: `🟡［TBD: 例 named volume ］`
- 🟡 バージョニング・オブジェクトロックの検証有無: `🟡［TBD: 例 対象外 ］`
- 🔵 RustFS のマルチパートアップロード上限・既定パートサイズ: `🔵［要検証］`
