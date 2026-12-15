# testsite

各種技術検証用のテストプロジェクト。目的ごとにサブプロジェクトを分ける。

## サブプロジェクト

| サブプロジェクト | ディレクトリ | 概要 | 設計書 |
|---|---|---|---|
| ストレージ検証 | [`storage-test/`](storage-test/) | RustFS（S3互換）を Docker で起動し、S3(HTTPS) / FTP / FTPS / SFTP で操作を検証。Java テストアプリは別コンテナ。 | [docs/storage/](docs/storage/) |
| FCM WebPush 検証 | [`fcm-test/`](fcm-test/) | 利用者向け WebPush 購読サイト（**静的のみ**。Firebase 匿名認証 + Firestore。複数チャネルの登録・解除・購読状態表示）と、Digest 認証付き管理サイト（`/admin`）。 | [docs/fcm/](docs/fcm/) |
| S3 共有リンク通知 | [`s3-share-notify/`](s3-share-notify/) | 管理画面からファイルを RustFS に置き、期限付き署名 URL を FCM トピックへ配信。FCM 未設定なら MOCK。Codespaces（`.devcontainer/s3-share-notify/`）で Docker 自動起動・ポート外部公開（管理画面はメールのワンタイムパスワード＋パスキー認証）。 | [README](s3-share-notify/README.md)・[構成図](docs/s3-share-notify/00-architecture.html) |
| FCM 通知配信 | [`fcm-notify/`](fcm-notify/) | 利用者が受信ページ（**静的のみ**）で通知の種類を選び、管理者が管理画面から種類ごとに配信。登録内容は Firestore に保存し、管理サーバー（Java 17。単独起動と Tomcat 9）は外部から接続できない場所に置ける。Codespaces（`.devcontainer/fcm-notify/`）で Docker 自動起動。 | [README](fcm-notify/README.md)・[要求仕様書](docs/fcm-notify/requirements.md) |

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
  - [01 利用者向け WebPush 購読サイト設計（静的）](docs/fcm/01-webpush-subscribe-site.md)
  - [02 管理サイト設計（Digest 認証）](docs/fcm/02-admin-site.md)
  - [03 データ設計（Firestore）](docs/fcm/03-api-and-data.md)
  - [04 利用者向け購読サイトの画面仕様（文言・状態）](docs/fcm/04-subscribe-screen-user.md)
- S3 共有リンク通知
  - [00 構成図（HTML）](docs/s3-share-notify/00-architecture.html)
- FCM 通知配信
  - [要求仕様書](docs/fcm-notify/requirements.md)・[調査資料](docs/fcm-notify/requirements-research.md)
  - [設計書](docs/fcm-notify/design.md)
  - [導入と運用の手順書](docs/fcm-notify/setup.md)

## 状態（2026-12-10）

- ストレージ検証: ✅ 実装・実機検証済（RustFS 1.0.7。FTP/FTPS/HTTPS はネイティブ、SFTP は rclone）。手順は [docs/storage/00-overview.md §6](docs/storage/00-overview.md#6-起動実行手順)
- FCM WebPush: 利用者向け静的サイト ✅ 実装（Firestore ルール 20 件・ブラウザ E2E 4 件をエミュレータで検証）、管理サイトは Digest 認証の骨格のみ。実プッシュ送受信は Firebase プロジェクト準備後に検証
