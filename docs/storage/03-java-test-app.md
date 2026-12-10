# 03 Java テストアプリ設計

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 概要

- RustFS（とゲートウェイ）に対し、各プロトコルで操作を実行し結果を出力する **CLI テストアプリ**。
- RustFS とは **別コンテナ** で起動し、docker network `storage-net` 経由で接続する。
- 1 回の実行でシナリオ（プロトコル × 操作）をまとめて流し、成功/失敗をレポートする。

## 2. 技術スタック

| 項目 | 採用 | 備考 |
|---|---|---|
| Java | 21（LTS） | `🟡［TBD: 例 Eclipse Temurin 21 ］` |
| ビルド | Gradle (Kotlin DSL) | `🟡［TBD: 例 Maven でも可 ］` |
| S3 (HTTPS) | AWS SDK for Java v2 `s3` | path-style 必須 |
| FTP / FTPS | Apache Commons Net (`FTPClient` / `FTPSClient`) | |
| SFTP | Apache MINA SSHD (`sshd-sftp`) | `🟡［TBD: 例 JSch(mwiede fork) と比較して決定 ］` |
| CLI | picocli | |
| ログ | SLF4J + Logback | |
| テスト | JUnit 5 + Testcontainers（任意） | `🟡［TBD: CI で回すか ］` |

## 3. パッケージ構成（案）

```
com.example.storagetest
├── Main.java                    # picocli エントリポイント
├── config/AppConfig.java        # 環境変数/YAML 読込
├── client/
│   ├── StorageClient.java       # 共通インタフェース
│   ├── S3HttpsClient.java
│   ├── FtpClient.java           # FTP / FTPS（tls フラグで切替）
│   └── SftpClient.java
├── scenario/
│   ├── Scenario.java
│   └── StandardScenario.java    # 標準テスト手順
└── report/
    ├── Result.java
    └── ReportWriter.java        # コンソール + JSON/Markdown 出力
```

## 4. 共通インタフェース

```java
public interface StorageClient extends AutoCloseable {
    String protocol();                                   // "https" | "ftp" | "ftps" | "sftp"
    void connect();
    boolean supportsCreateBucket();
    void createBucket(String bucket);
    void createFolder(String bucket, String folderPath); // 末尾 "/" 正規化
    void upload(String bucket, String key, Path local);
    void download(String bucket, String key, Path local);
    void delete(String bucket, String key);
    List<String> list(String bucket, String prefix);
}
```

### プロトコル別の実装方針

| 操作 | S3HttpsClient | FtpClient (FTP/FTPS) | SftpClient |
|---|---|---|---|
| createBucket | `CreateBucket` | `makeDirectory("/"+bucket)` | `mkdir("/"+bucket)` |
| createFolder | `PutObject(key="dir/", 0byte)` | `makeDirectory` | `mkdir` |
| upload | `PutObject`（大容量は Multipart: `🟡［TBD: 例 閾値 16MB ］`） | `storeFile`（バイナリモード） | `put` |
| download | `GetObject` | `retrieveFile` | `get` |
| delete | `DeleteObject` | `deleteFile` | `rm` |

> [!CAUTION]
> 🔴 **重要（FTP）**
> - `setFileType(FTP.BINARY_FILE_TYPE)` を必ず設定（ASCII モードだとバイナリが壊れる）。
> - `enterLocalPassiveMode()` を使用（コンテナ間ではアクティブモード不可）。
> - FTPS は `FTPSClient(false)`（Explicit）+ 接続後 `execPBSZ(0)` / `execPROT("P")` でデータチャネルも暗号化。
> - FTPS のデータチャネルで **TLS セッション再利用** を要求するサーバがある: `🔵［要検証: rclone で必要か。必要なら再利用対応の実装が必要］`

> [!CAUTION]
> 🔴 **重要（TLS / SSH 信頼）**
> - HTTPS/FTPS: 自己署名 CA を truststore に登録し `-Djavax.net.ssl.trustStore=` で指定。全信頼は禁止。
> - SFTP: ホスト鍵検証を行う。known_hosts: `🔴［重要: 例 /app/config/known_hosts をマウント ］`

## 5. 設定（環境変数案）

| 変数 | 例 | 区分 |
|---|---|---|
| `S3_ENDPOINT` | `https://tls-proxy:443` | |
| `S3_REGION` | `🟡［TBD: 例 us-east-1 ］` | SDK 必須項目 |
| `S3_ACCESS_KEY` / `S3_SECRET_KEY` | — | 🔴 |
| `FTP_HOST` / `FTP_PORT` | `gw-ftp` / `21` | |
| `FTPS_HOST` / `FTPS_PORT` | `🟡［TBD: 例 gw-ftp / 21 ］` | |
| `FTP_USER` / `FTP_PASS` | — | 🔴 |
| `SFTP_HOST` / `SFTP_PORT` | `gw-sftp` / `22` | |
| `SFTP_USER` / `SFTP_PASS` | — | 🔴 |
| `TRUSTSTORE_PATH` / `TRUSTSTORE_PASS` | `/app/certs/truststore.p12` | 🔴 |
| `TEST_PROTOCOLS` | `https,ftp,ftps,sftp` | 実行対象 |
| `TEST_BUCKET_PREFIX` | `🟡［TBD: 例 it- ］` | |

## 6. 標準シナリオ

プロトコルごとに以下を順に実行する。各ステップの結果（OK/NG/SKIP・所要時間・エラー）を記録。

1. 接続
2. バケット作成 `{prefix}{protocol}-{yyyyMMddHHmmss}`（非対応なら SKIP、既存バケットを使用）
3. フォルダ作成 `folder1/sub1/`
4. 一覧でフォルダ存在確認
5. アップロード（テキスト小 / バイナリ `🟡［TBD: 例 1KB, 10MB, 100MB ］` / 日本語ファイル名 `🟡［TBD］`）
6. ダウンロード → **SHA-256 比較** で一致確認
7. 削除 → 一覧で消えたことを確認
8. 後片付け（テストバケット削除: `🟡［TBD: 例 --keep オプションで残せるようにする ］`）

> [!WARNING]
> 🟡 **あとで設計** — 相互運用テスト（FTP でアップロード → S3 でダウンロード 等のクロスプロトコル確認）を入れるか: `🟡［TBD: 例 入れる。マトリクス 4×4 ］`

## 7. 出力

- コンソール: 表形式サマリ
- ファイル: `🟡［TBD: 例 /app/results/result-{timestamp}.json と .md ］`（volume マウントでホストに出す）
- 終了コード: 全 OK=0 / NG あり=1 / 設定エラー=2

## 8. コンテナ

```dockerfile
# マルチステージ（案）
FROM gradle:🟡TBD-jdk21 AS build
WORKDIR /src
COPY . .
RUN gradle --no-daemon shadowJar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/libs/*-all.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
CMD ["run", "--all"]
```

```yaml
  java-test-app:
    build: ./java-test-app
    env_file: .env
    volumes:
      - ./certs/truststore.p12:/app/certs/truststore.p12:ro
      - ./results:/app/results
    depends_on:
      rustfs: { condition: service_healthy }
    networks: [storage-net]
    profiles: ["test"]          # docker compose --profile test run --rm java-test-app
```

> [!WARNING]
> 🟡 **あとで設計** — Java アプリを RustFS と同一 compose に入れるか、別 compose（`external: true` ネットワーク参加）にするか: `🟡［TBD: 例 別 compose ファイル storage-test/java-test-app/compose.yaml、ネットワークは external ］`
> 「別の docker から」の要件を厳密に満たすなら別 compose 推奨。

## 9. 実行例（案）

```bash
docker compose --profile test run --rm java-test-app run --protocols https,sftp
docker compose --profile test run --rm java-test-app upload --protocol ftps --bucket b1 --key a/b.txt --file /app/data/b.txt
```
