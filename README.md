# testsite

各種技術検証用のテストプロジェクト。目的ごとにサブプロジェクトを分ける。

## サブプロジェクト

| サブプロジェクト | ディレクトリ | 概要 | 設計書 |
|---|---|---|---|
| ストレージ検証 | [`storage-test/`](storage-test/) | RustFS（S3互換）を Docker で起動し、S3(HTTPS) / FTP / FTPS / SFTP で操作を検証。Java テストアプリは別コンテナ。 | [docs/storage/](docs/storage/) |
| FCM WebPush 検証 | [`fcm-test/`](fcm-test/) | 公開 WebPush 購読サイト（複数チャネルの購読登録・解除・購読状態表示）と、Digest 認証付き管理サイト。 | [docs/fcm/](docs/fcm/) |

## 設計書一覧

- [凡例（色分け・穴あき記法）](docs/00-legend.md) ← **最初に読む**
- ストレージ検証
  - [00 全体概要](docs/storage/00-overview.md)
  - [01 RustFS 起動環境設計](docs/storage/01-rustfs-environment.md)
  - [02 プロトコル設計（FTP/FTPS/SFTP）](docs/storage/02-protocol-gateway.md)
  - [03 Java テストアプリ設計](docs/storage/03-java-test-app.md)
  - [04 検証結果](docs/storage/04-verification-results.md)
- FCM WebPush 検証
  - [00 全体概要](docs/fcm/00-overview.md)
  - [01 公開 WebPush 購読サイト設計](docs/fcm/01-webpush-subscribe-site.md)
  - [02 管理サイト設計（Digest 認証）](docs/fcm/02-admin-site.md)
  - [03 API・データ設計](docs/fcm/03-api-and-data.md)

## 状態（2026-12-10）

- ストレージ検証: ✅ 実装・実機検証済（RustFS 1.0.7。FTP/FTPS/HTTPS はネイティブ、SFTP は rclone）。手順は [docs/storage/00-overview.md §6](docs/storage/00-overview.md#6-起動実行手順)
- FCM WebPush: 設計 + 管理サイト Digest 認証の骨格のみ実装・テスト済。プッシュ送受信は Firebase プロジェクト準備後に検証
