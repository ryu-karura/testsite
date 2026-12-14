# 11 Firebase プロジェクトの準備

本番の FCM で通知を送るために、Firebase コンソールで次の 3 つを用意する。

| 値 | 用途 | 扱い |
|---|---|---|
| サービスアカウント鍵（JSON） | サーバーが FCM に送信し、トピック購読を登録する | **秘密**。漏れると誰でもこのプロジェクトから通知を送れる |
| Web アプリ設定（`firebaseConfig`） | 受信ページがブラウザで Firebase を初期化する | 公開してよい値（ページの中に入る） |
| VAPID 公開鍵 | 受信ページが通知用のトークンを取得する | 公開してよい値 |

作業はすべて https://console.firebase.google.com/ で行う。Google アカウントが必要。

## 1. プロジェクトを作る

1. 「プロジェクトを作成」を押す。
2. プロジェクト名を入れる（例: `fcm-notify`）。
3. Google アナリティクスは不要なのでオフにしてよい。
4. 作成が終わるまで待つ。

既存のプロジェクトを使ってもよい。ただし、本番と検証を分けたい場合は、検証用に別プロジェクトを作る方法もある（このときは 2〜4 をプロジェクトごとに行う）。

## 2. Web アプリを登録して設定値を取る

1. プロジェクトの概要ページで「アプリを追加」→ ウェブ（`</>` のアイコン）を選ぶ。
2. アプリのニックネームを入れる（例: `fcm-notify-web`）。Firebase Hosting は不要なのでチェックしない。
3. 「アプリを登録」を押すと、次のような `firebaseConfig` が表示される。

   ```js
   const firebaseConfig = {
     apiKey: "AIza...",
     authDomain: "fcm-notify-xxxx.firebaseapp.com",
     projectId: "fcm-notify-xxxx",
     storageBucket: "fcm-notify-xxxx.firebasestorage.app",
     messagingSenderId: "123456789012",
     appId: "1:123456789012:web:abcdef..."
   };
   ```

4. この中身を **JSON に直して**、`firebase-web-config.json` という名前で保存する。キーを `"` で囲み、最後の `;` と `const firebaseConfig =` を取る。

   ```json
   {"apiKey":"AIza...","authDomain":"fcm-notify-xxxx.firebaseapp.com","projectId":"fcm-notify-xxxx","storageBucket":"fcm-notify-xxxx.firebasestorage.app","messagingSenderId":"123456789012","appId":"1:123456789012:web:abcdef..."}
   ```

あとで確認したい場合は、プロジェクトの設定（歯車）→「全般」→「マイアプリ」で同じ値を見られる。

## 3. VAPID 鍵（Web Push 証明書）を作る

1. プロジェクトの設定（歯車）→「Cloud Messaging」タブを開く。
2. 「Firebase Cloud Messaging API (V1)」が「有効」になっていることを確認する。無効なら、表示されるリンクから Google Cloud コンソールで有効にする。
3. 同じページの「ウェブの構成」→「ウェブプッシュ証明書」で「鍵ペアを生成」を押す。
4. 表示された「鍵ペア」の文字列（`B` で始まる長い文字列）を控える。これが `FCM_VAPID_KEY`。

## 4. サービスアカウント鍵を作る

1. プロジェクトの設定（歯車）→「サービス アカウント」タブを開く。
2. 「Firebase Admin SDK」が選ばれた状態で「新しい秘密鍵を生成」→「キーを生成」を押す。
3. JSON ファイルがダウンロードされる。これが `FCM_SERVICE_ACCOUNT_JSON`。

注意:

- このファイルは**一度しかダウンロードできない**。なくしたら作り直す（古い鍵は削除する）。
- Git の管理下（このリポジトリの中など）に置かない。チャットやメールに貼らない。
- 鍵の作成が「組織のポリシーで禁止されています」と拒否される場合は、Google Workspace などの組織に属するプロジェクトになっている。個人の Google アカウントで作ったプロジェクトを使うか、組織の管理者に相談する。

## 5. 3 つが同じプロジェクトのものか確認する

- サービスアカウント鍵の `project_id` と、Web アプリ設定の `projectId` が同じであること。
- 違うプロジェクトの組み合わせだと、受信ページの購読が `SENDER_ID_MISMATCH` などのエラーで失敗する。

## 6. （任意）Web の API キーを制限する

`apiKey` は公開される値だが、使える場所を制限しておくと、他のサイトでの流用を防げる。

1. https://console.cloud.google.com/apis/credentials を開き、同じプロジェクトを選ぶ。
2. 「Browser key (auto created by Firebase)」を開く。
3. 「アプリケーションの制限」で「ウェブサイト」を選び、受信ページを置くドメインを登録する。
   - 例: `https://*.app.github.dev/*`（Codespaces で検証する間）、`https://example.sakura.ne.jp/*`（本番）
4. 制限を変えたら、段階 3 の検証で購読がまだ通ることを確認する。

## 完了の確認

- [ ] `firebase-web-config.json`（JSON として正しい形）
- [ ] VAPID 公開鍵の文字列
- [ ] サービスアカウント鍵の JSON ファイル
- [ ] `project_id` と `projectId` が一致している

次は [12-secrets-config.md](12-secrets-config.md)。
