# fcm-notify

Web プッシュ通知の配信システム。利用者は受信ページで受け取りたい種類を選び、管理者は管理画面から種類ごとに通知を送る。

- 受信ページは静的ファイルだけ。iPhone・iPad は iOS / iPadOS 16.4 以上で使える
- 管理サーバーは Java 17（単独起動と Tomcat 9）。外部から接続できない場所に置ける
- 登録内容は Firestore に保存する。Firebase は無料の Spark プランで使う

| 文書 | 内容 |
|---|---|
| [導入と運用の手順書](../docs/fcm-notify/setup.md) | Firebase の準備、公開、起動、確認、運用、困ったとき |
| [要求仕様書](../docs/fcm-notify/requirements.md) | 何を実現するか |
| [設計書](../docs/fcm-notify/design.md) | どう実現しているか |

## すぐに動かす

Docker が必要。Firebase を準備していなくても、画面を確かめられる。

```bash
bash scripts/start.sh
```

- 受信ページ: http://localhost:8090/（Firebase の設定がない間は「受け付けを停止しています」）
- 管理画面: http://localhost:8091/（Firebase の設定がない間は MOCK。送信せず履歴だけ残す）
- 最初のログインに使うワンタイムパスワードは、`docker compose logs admin` に出る

設定は `.env` に書く。見本は [.env.example](.env.example)。

## フォルダ

| フォルダ | 内容 |
|---|---|
| [site/](site/) | 受信ページ。設定は `config.js`、トピックの一覧は `topics.json` |
| [admin/](admin/) | 管理サーバー。設定の見本は [config.sample.ini](admin/config.sample.ini) |
| [firebase/](firebase/) | Firestore のセキュリティルール |
| `docker/`、`scripts/`、`compose.yaml` | Docker での起動 |
| [tests/](tests/) | 自動テスト。`bash tests/run.sh [admin\|admin-tomcat]` |
