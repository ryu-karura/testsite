# 03 Java テストアプリ設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 概要

- RustFS（とゲートウェイ）に対し各プロトコルで操作を実行し、結果を出力する **CLI テストアプリ**。
- RustFS とは **別の compose プロジェクト**（`storage-test-app`）で起動し、外部ネットワーク `storage-net` 経由で接続する。
- **S3 API を「正」（オラクル）** として、各プロトコルの操作結果が S3 上の実体と一致するかを突き合わせる。
- 実装: [`storage-test/java-test-app/`](../../storage-test/java-test-app/)

## 2. 技術スタック（✅ 実装済み）

| 項目 | 採用 | バージョン |
|---|---|---|
| Java | 21 | eclipse-temurin:21-jre |
| ビルド | Maven（shade で fat jar） | maven:3.9-eclipse-temurin-21 |
| S3 (HTTPS) | AWS SDK for Java v2 `s3` + `url-connection-client` | 2.60.3 |
| FTP / FTPS | Apache Commons Net | 3.13.0 |
| SFTP | Apache MINA SSHD `sshd-sftp` | 2.20.1 |
| ログ | slf4j-simple | 2.0.17 |

CLI フレームワーク（picocli）は使わず、環境変数で設定する方式にした。

## 3. パッケージ構成

```
com.example.storagetest
├── Main.java                 # シナリオ実行・相互運用確認・後片付け・終了コード
├── client/
│   ├── StorageClient.java    # 共通インタフェース
│   ├── S3HttpsClient.java    # S3（オラクル機能: rawKeys / deleteBucketRecursive）
│   ├── FtpClient.java        # FTP / FTPS（tls フラグで切替）
│   └── SftpClient.java       # SFTP（ホスト鍵フィンガープリント検証）
└── report/
    ├── Result.java
    └── ReportWriter.java     # コンソール表 + Markdown
```

## 4. 共通インタフェース

```java
public interface StorageClient extends AutoCloseable {
    String protocol();                                   // https | ftp | ftps | sftp
    void connect() throws Exception;
    void createBucket(String bucket) throws Exception;
    void createFolder(String bucket, String folderPath) throws Exception;  // "a/b"
    void upload(String bucket, String key, Path local) throws Exception;
    void download(String bucket, String key, Path local) throws Exception;
    void delete(String bucket, String key) throws Exception;
    List<String> list(String bucket, String prefix) throws Exception;     // フォルダは末尾 "/"
}
```

| 操作 | S3HttpsClient | FtpClient | SftpClient |
|---|---|---|---|
| createBucket | `CreateBucket` | `MKD /{bucket}` | `mkdir /{bucket}` |
| createFolder | `PutObject("dir/", 0byte)` | 階層ごとに `MKD` | 階層ごとに `mkdir` |
| upload | `PutObject` | `STOR`（BINARY） | `write` stream（親フォルダ自動作成） |
| download | `GetObject` | `RETR` | `read` stream |
| delete | `DeleteObject` | `DELE` | `remove` |

> [!CAUTION]
> 🔴 **重要（実装上の必須事項）**
> - FTP: `setFileType(BINARY)`・`enterLocalPassiveMode()`・`setControlEncoding("UTF-8")`。
> - FTPS: `FTPSClient(false)`（Explicit）+ `execPBSZ(0)` / `execPROT("P")` + `setEndpointCheckingEnabled(true)`（ホスト名検証）。
> - HTTPS/FTPS の信頼: `TRUSTSTORE_PATH` の PKCS12 を `javax.net.ssl.trustStore` に設定。全信頼は禁止。
> - SFTP: `SFTP_HOST_KEY_FINGERPRINT`（`SHA256:...`）と一致しないホスト鍵は拒否。**未設定時は接続を拒否し、実際の鍵を表示**する（TOFU を手動で行う）。

## 5. 設定（環境変数）

| 変数 | 既定値 | 区分 |
|---|---|---|
| `S3_ENDPOINT` | `https://rustfs:9000` | |
| `S3_REGION` | `us-east-1` | SDK 必須。RustFS は任意値で可 |
| `S3_ACCESS_KEY` / `S3_SECRET_KEY` | — | 🔴 |
| `FTP_HOST` / `FTP_PORT` | `rustfs` / `2121` | |
| `FTPS_HOST` / `FTPS_PORT` | `rustfs` / `2990` | ホスト名は証明書 SAN と一致させる |
| `FTP_USER` / `FTP_PASS` | S3 のキーを流用 | 🔴 |
| `SFTP_HOST` / `SFTP_PORT` | `gw-sftp` / `2022` | |
| `SFTP_USER` / `SFTP_PASS` | — | 🔴 |
| `SFTP_HOST_KEY_FINGERPRINT` | — | 🔴 |
| `TRUSTSTORE_PATH` / `TRUSTSTORE_PASS` | — / `changeit` | 🔴 |
| `TEST_PROTOCOLS` | `https,ftp,ftps,sftp` | |
| `TEST_LARGE_MB` | `10` | 大きいファイルのサイズ（100 で確認済） |
| `TEST_BUCKET_PREFIX` | `it-` | |
| `TEST_KEEP` | `false` | `true` でテストバケットを残す |
| `RESULT_DIR` | — | Markdown 出力先 |

## 6. シナリオ

プロトコルごとに以下を実行し、各ステップで S3 の実体を確認する。

| No | ステップ | 判定 |
|---|---|---|
| 01 | 接続・ログイン | |
| 02 | バケット作成 `it-{proto}-{ts}` | S3 にバケットが存在 |
| 03 | 空フォルダ作成 `folder1/sub1` | S3 に `folder1/sub1/` マーカーが存在 |
| 04 | アップロード（テキスト / 1MB / 10MB / 日本語名） | S3 に **即時** 存在 |
| 05 | ダウンロード | **SHA-256 一致** |
| 06 | `folder1/` 一覧 | |
| 07 | 削除 | S3 から消えている |
| 11 | 相互運用: 各プロトコルで put → S3 で get | SHA-256 一致 |
| 12 | 相互運用: S3 で put → 各プロトコルで get | SHA-256 一致 |
| 13 | 相互運用: S3 で作ったフォルダマーカーが見える | 一覧に含まれる |

最後にテストバケットを S3 で削除（`TEST_KEEP=true` で残す）。終了コード: NG なし=0 / NG あり=1。

## 7. コンテナ

- [`Dockerfile`](../../storage-test/java-test-app/Dockerfile): マルチステージ（Maven でビルド → JRE で実行）。
- 社内プロキシ等で追加 CA が必要な場合のみ `--secret id=extra_ca,src=<ca.pem>` と `--build-arg MAVEN_OPTS=...` を渡す（バンドル内の複数証明書を全て取り込む）。
- [`compose.yaml`](../../storage-test/java-test-app/compose.yaml): `networks.storage-net.external: true`、`../certs` を読取専用、`../results` に結果出力。

```bash
cd storage-test/java-test-app
docker compose build
set -a; . ../.env; set +a
docker compose run --rm java-test-app                         # 全プロトコル
TEST_PROTOCOLS=https,sftp docker compose run --rm java-test-app
TEST_LARGE_MB=100 docker compose run --rm java-test-app
```

## 8. 今後

- 🟡 JUnit + Testcontainers 化して CI で回すか: `🟡［TBD］`
- 🟡 単発操作（upload だけ等）のサブコマンド: `🟡［TBD: 必要になったら追加］`
