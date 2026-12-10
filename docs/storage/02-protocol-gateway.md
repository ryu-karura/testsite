# 02 プロトコルゲートウェイ設計（FTP / FTPS / SFTP）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 背景

RustFS は S3 API を提供する。FTP / FTPS / SFTP をネイティブ提供するかは 🔵要検証。
未対応の場合に備え、S3 をバックエンドとする **プロトコルゲートウェイ** を別コンテナで立てる。

> [!NOTE]
> 🔵 **要検証** — RustFS ネイティブの FTP/FTPS/SFTP 機能: `🔵［要検証: 有無・起動オプション・ユーザ管理方法］`
> 対応していた場合は本書の「方式 A」で記載を埋め、ゲートウェイは比較用に残すか削除するか決める: `🟡［TBD］`

## 2. 方式

| 方式 | 内容 | 状態 |
|---|---|---|
| A. RustFS ネイティブ | RustFS の FTP/SFTP 機能を使う | 🔵 要検証 |
| B. rclone serve（採用案） | `rclone serve ftp` / `rclone serve sftp` で S3 リモートを公開 | 設計中 |
| C. 専用 FTP/SFTP サーバ + s3fs マウント | vsftpd / OpenSSH + s3fs-fuse | 予備案（FUSE 特権が必要なため非推奨） |

## 3. 方式 B: rclone serve 設計

### 3.1 rclone リモート定義（rclone.conf 案）

```ini
[rustfs]
type = s3
provider = Other
endpoint = http://rustfs:9000
access_key_id = ${GW_ACCESS_KEY}     ; 🔴 専用ユーザのキー
secret_access_key = ${GW_SECRET_KEY} ; 🔴
force_path_style = true
directory_markers = true             ; 🔴 空フォルダ保持に必須
```

> [!CAUTION]
> 🔴 **重要** — `directory_markers = true`（= `--s3-directory-markers`）がないと、FTP の `MKD` / SFTP の `mkdir` で作った空フォルダは S3 上に実体がなく、一覧から消える。

### 3.2 サービス構成

| サービス | コマンド（案） | ポート |
|---|---|---|
| gw-ftp | `rclone serve ftp rustfs: --addr :21 --passive-port 30000-30009 --public-ip ${FTP_PUBLIC_IP} --user ${FTP_USER} --pass ${FTP_PASS} --cert /certs/server.crt --key /certs/server.key` | 21, 30000-30009 |
| gw-sftp | `rclone serve sftp rustfs: --addr :22 --user ${SFTP_USER} --pass ${SFTP_PASS} --key /keys/ssh_host_ed25519_key` | 22 |

> [!NOTE]
> 🔵 **要検証**
> - `rclone serve ftp` に `--cert/--key` を渡した場合の挙動（Explicit FTPS か / 平文 FTP を同時に許可するか）: `🔵［要検証］`
> - 平文 FTP と FTPS を同一ポートで両立できない場合、**サービスを 2 つに分ける**: `🟡［TBD: 例 gw-ftp :21（平文）, gw-ftps :990 or :2121（TLS） ］`

### 3.3 認証

| プロトコル | 方式 | 値 |
|---|---|---|
| FTP | ユーザ/パスワード | `🔴［重要: 例 ftpuser / 環境変数 FTP_PASS ］` |
| FTPS | ユーザ/パスワード + TLS | FTP と同じ |
| SFTP | パスワード | `🔴［重要: 例 sftpuser / 環境変数 SFTP_PASS ］` |
| SFTP | 公開鍵（任意） | `🟡［TBD: 例 --authorized-keys /keys/authorized_keys ］` |

> [!CAUTION]
> 🔴 **重要**
> - 平文 FTP は資格情報が平文で流れる。**docker 内部ネットワーク限定** で使い、ホストへ公開する場合も 127.0.0.1 バインドにする: `🔴［重要: 例 "127.0.0.1:2121:21" ］`
> - SFTP ホスト鍵はコンテナ再作成で変わらないよう **永続化** する（変わると known_hosts 不一致で接続拒否）。

### 3.4 パス対応

ゲートウェイ上のパスと S3 の対応:

| FTP/SFTP パス | S3 |
|---|---|
| `/` | バケット一覧 |
| `/{bucket}` | バケット |
| `/{bucket}/{dir}/` | プレフィックス（ディレクトリマーカー `dir/`） |
| `/{bucket}/{dir}/{file}` | オブジェクト `dir/file` |

- ルート直下での `MKD /{name}` / `mkdir /{name}` → **バケット作成** になる想定。`🔵［要検証: rclone の S3 バックエンドでルート mkdir がバケット作成になるか］`
- バケット削除（`RMD /{bucket}`）の扱い: `🟡［TBD: 例 検証対象外 / 空バケットのみ許可 ］`

### 3.5 compose.yaml（抜粋・案）

```yaml
  gw-ftp:
    image: rclone/rclone:🟡TBD_TAG
    command: >
      serve ftp rustfs: --addr :21
      --passive-port 30000-30009 --public-ip ${FTP_PUBLIC_IP}
      --user ${FTP_USER} --pass ${FTP_PASS}
      --cert /certs/server.crt --key /certs/server.key
    volumes:
      - ./gateway/rclone.conf:/config/rclone/rclone.conf:ro
      - ./certs:/certs:ro
    ports: ["127.0.0.1:2121:21", "127.0.0.1:30000-30009:30000-30009"]
    depends_on: [rustfs]
    networks: [storage-net]

  gw-sftp:
    image: rclone/rclone:🟡TBD_TAG
    command: >
      serve sftp rustfs: --addr :22
      --user ${SFTP_USER} --pass ${SFTP_PASS}
      --key /keys/ssh_host_ed25519_key
    volumes:
      - ./gateway/rclone.conf:/config/rclone/rclone.conf:ro
      - ./gateway/keys:/keys:ro        # 🔴 ホスト鍵永続化
    ports: ["127.0.0.1:2222:22"]
    depends_on: [rustfs]
    networks: [storage-net]
```

> [!WARNING]
> 🟡 **あとで設計** — rclone.conf 内の秘密情報の渡し方: `🟡［TBD: 例 RCLONE_CONFIG_RUSTFS_ACCESS_KEY_ID 等の環境変数で上書き、conf にはキーを書かない ］`

## 4. 既知の制約（想定）

- FTP の `APPE`（追記）・`REST`（途中再開）は S3 の性質上非対応または全量再送になる: `🔵［要検証］`
- 大容量ファイルはゲートウェイがキャッシュする場合がある。キャッシュ設定: `🟡［TBD: 例 --vfs-cache-mode writes ］`
- ファイル名の文字コード（日本語ファイル名）: `🟡［TBD: 例 UTF-8 のみ検証。FTP は OPTS UTF8 ON を送る ］`
