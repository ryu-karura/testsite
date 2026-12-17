# testsite

各種技術検証用のテストプロジェクト。目的ごとにサブプロジェクトを分ける。

## サブプロジェクト

| サブプロジェクト | ディレクトリ | 概要 | 設計書 |
|---|---|---|---|
| FCM 通知配信 | [`fcm-notify/`](fcm-notify/) | 利用者が受信ページ（**静的のみ**）で通知の種類を選び、管理者が管理画面から種類ごとに配信。登録内容は Firestore に保存し、管理サーバー（Java 17。単独起動と Tomcat 9）は外部から接続できない場所に置ける。Codespaces（`.devcontainer/fcm-notify/`）で Docker 自動起動。 | [README](fcm-notify/README.md)・[要求仕様書](docs/fcm-notify/requirements.md) |

## 設計書一覧

- [凡例（色分け・穴あき記法）](docs/00-legend.md)（今の文書では使っていない）
- FCM 通知配信
  - [要求仕様書](docs/fcm-notify/requirements.md)・[調査資料](docs/fcm-notify/requirements-research.md)
  - [設計書](docs/fcm-notify/design.md)
  - [導入と運用の手順書](docs/fcm-notify/setup.md)

## 状態（2026-12-16）

- FCM 通知配信: 実装済み。Firestore エミュレータと偽の FCM による自動テストは成功。実際の Firebase と iPhone・iPad の実機では未確認。確認の手順は [導入と運用の手順書](docs/fcm-notify/setup.md) の 10 章
