# 02 プロトコル設計（FTP / FTPS / SFTP）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 結論（✅ 2026-12-10 検証）

| プロトコル | 提供方法 | 根拠 |
|---|---|---|
| FTP | **RustFS ネイティブ**（libunftp 0.24 ベース） | `RUSTFS_FTP_*` で起動・操作確認 |
| FTPS（Explicit） | **RustFS ネイティブ** | `RUSTFS_FTPS_*` で起動・操作確認 |
| SFTP | **rclone serve sftp（ゲートウェイ）** | 公式イメージの既定 feature は「ftps + webdav」。SFTP は別 feature（`rustfs-protocols/sftp`）で、公式イメージでは待受なし |

> [!WARNING]
> 🟡 **あとで設計** — SFTP をネイティブにしたい場合は `sftp` feature 付きで RustFS を自前ビルドする: `🟡［TBD: 自前ビルドするか / rclone のままか ］`

## 2. FTP / FTPS（RustFS ネイティブ）

### 2.1 パス対応（✅確認）

| FTP パス | S3 |
|---|---|
| `/` | バケット一覧 |
| `MKD /{bucket}` | バケット作成 |
| `RMD /{bucket}` | バケット削除（空のとき） |
| `/{bucket}/{dir}/{file}` | オブジェクト `dir/file` |
| `MKD /{bucket}/{dir}` | ❌ 257 を返すが **何も作られない** |

### 2.2 挙動メモ（✅確認）

- 認証: **S3 アクセスキー / シークレットキー**。誤りは `530`。
- FTPS ポートに平文でログインすると `534`（TLS 必須）。
- `DELE` は存在しないキーでも `250`（S3 DeleteObject と同じく冪等）。
- `STOR` で中間フォルダを作る必要はない（キー接頭辞になる）。
- ファイルを全部消すとフォルダも一覧から消える（マーカーがないため）。
- `FEAT` は拡張を返さない（`211 END` のみ）。
- 日本語ファイル名は UTF-8 で問題なし。
- Apache Commons Net の FTPS（`PROT P`）で TLS セッション再利用の問題は発生しなかった。

> [!CAUTION]
> 🔴 **重要（PASV）**
> - `RUSTFS_FTP(S)_EXTERNAL_IP` を空文字で設定 → PASV 応答が壊れ `425 Could not resolve DNS address ''`。**設定しないか、正しい IP を入れる**。
> - パッシブポート範囲はホスト公開時に compose の `ports` と一致させる（FTP: 30000-30009、FTPS: 30010-30019）。

## 3. SFTP（rclone serve sftp）

### 3.1 構成（✅ 実装: `storage-test/compose.yaml` の `gw-sftp`）

```yaml
  gw-sftp:
    image: rclone/rclone:${RCLONE_TAG}       # 1.76.1 で検証
    command:
      - serve
      - sftp
      - "s3:"
      - --addr=:2022
      - --user=${SFTP_USER}
      - --pass=${SFTP_PASS}
      - --key=/keys/ssh_host_ecdsa_key
      - --vfs-cache-mode=off
      - --dir-cache-time=0s
    environment:                              # rclone.conf を使わず環境変数でリモート定義
      RCLONE_CONFIG_S3_TYPE: s3
      RCLONE_CONFIG_S3_PROVIDER: Other
      RCLONE_CONFIG_S3_ENDPOINT: https://rustfs:9000
      RCLONE_CONFIG_S3_ACCESS_KEY_ID: ${RUSTFS_ACCESS_KEY}
      RCLONE_CONFIG_S3_SECRET_ACCESS_KEY: ${RUSTFS_SECRET_KEY}
      RCLONE_CONFIG_S3_FORCE_PATH_STYLE: "true"
      RCLONE_CONFIG_S3_DIRECTORY_MARKERS: "true"
      RCLONE_CA_CERT: /certs/ca.crt
```

### 3.2 設定の根拠（✅ 実測）

| 設定 | 理由（実測） |
|---|---|
| `--vfs-cache-mode=off` | `writes` だと書込みが **非同期で約 5 秒後に S3 反映**。`off` で put 完了時点に反映（100MB で確認） |
| `--dir-cache-time=0s` | 既定 5 分。S3/FTP 側で追加したファイル・フォルダが SFTP から見えなかった |
| `DIRECTORY_MARKERS=true` | `mkdir` で `dir/` マーカーが作られ、空フォルダが残る |
| ホスト鍵 ECDSA P-256 | Ed25519 は Apache MINA SSHD（Java クライアント）が追加ライブラリなしで扱えず鍵交換失敗 |

> [!CAUTION]
> 🔴 **重要**
> - ホスト鍵は `gateway/gen-hostkey.sh` で **一度だけ** 生成し永続化。再生成するとクライアント側のフィンガープリント登録が無効になる。
> - rclone は S3 にルート資格情報で接続している。`🟡［TBD: 例 SFTP 用 IAM ユーザを作り最小権限にする ］`
> - SFTP ユーザは 1 つのみ（`--user/--pass`）。複数ユーザが必要なら `🟡［TBD: 例 --auth-proxy ］`

### 3.3 パス対応

| SFTP パス | S3 |
|---|---|
| `/` | バケット一覧 |
| `mkdir /{bucket}` | バケット作成 ✅ |
| `mkdir /{bucket}/{dir}` | マーカー `dir/` 作成 ✅ |
| `/{bucket}/{dir}/{file}` | オブジェクト `dir/file` |

## 4. 既知の制約・未検証

- 🔵 FTP の `APPE`（追記）・`REST`（途中再開）: `🔵［要検証］`
- 🔵 SFTP でのバケット削除（`rmdir /{bucket}`）: `🔵［要検証］`
- 🟡 WebDAV（RustFS ネイティブ）を検証対象に加えるか: `🟡［TBD］`
