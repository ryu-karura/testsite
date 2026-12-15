# testsite

各種技術検証用のテストプロジェクト。目的ごとにサブプロジェクトを分ける。

## サブプロジェクト

| サブプロジェクト | ディレクトリ | 概要 | 設計書 |
|---|---|---|---|
| ストレージ検証 | [`storage-test/`](storage-test/) | RustFS（S3互換）を Docker で起動し、S3(HTTPS) / FTP / FTPS / SFTP で操作を検証。Java テストアプリは別コンテナ。 | [docs/storage/](docs/storage/) |
| FCM 通知配信 | [`fcm-notify/`](fcm-notify/) | 利用者が受信ページ（**静的のみ**）で通知の種類を選び、管理者が管理画面から種類ごとに配信。登録内容は Firestore に保存し、管理サーバー（Java 17。単独起動と Tomcat 9）は外部から接続できない場所に置ける。Codespaces（`.devcontainer/fcm-notify/`）で Docker 自動起動。 | [README](fcm-notify/README.md)・[要求仕様書](docs/fcm-notify/requirements.md) |

## 設計書一覧

- [凡例（色分け・穴あき記法）](docs/00-legend.md) ← **最初に読む**
- ストレージ検証
  - [00 全体概要](docs/storage/00-overview.md)
  - [01 RustFS 起動環境設計](docs/storage/01-rustfs-environment.md)
  - [02 プロトコル設計（FTP/FTPS/SFTP）](docs/storage/02-protocol-gateway.md)
  - [03 Java テストアプリ設計](docs/storage/03-java-test-app.md)
  - [04 検証結果](docs/storage/04-verification-results.md)
- FCM 通知配信
  - [要求仕様書](docs/fcm-notify/requirements.md)・[調査資料](docs/fcm-notify/requirements-research.md)
  - [設計書](docs/fcm-notify/design.md)
  - [導入と運用の手順書](docs/fcm-notify/setup.md)

## 状態（2026-12-16）

- ストレージ検証: ✅ 実装・実機検証済（RustFS 1.0.7。FTP/FTPS/HTTPS はネイティブ、SFTP は rclone）。手順は [docs/storage/00-overview.md §6](docs/storage/00-overview.md#6-起動実行手順)
- FCM 通知配信: 実装済み。Firestore エミュレータと偽の FCM による自動テストは成功。実際の Firebase と iPhone・iPad の実機では未確認。確認の手順は [導入と運用の手順書](docs/fcm-notify/setup.md) の 10 章
