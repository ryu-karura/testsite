# 11 Firebase プロジェクトの準備

本番の FCM で通知を送るために、Firebase コンソールで次の 3 つを用意する。

| 値 | 用途 | 扱い |
|---|---|---|
| サービスアカウント鍵（JSON ファイル） | サーバーが FCM に送信し、トピック購読を登録する | **秘密**。漏れると誰でもこのプロジェクトから通知を送れる |
| Web アプリ設定（`firebaseConfig`） | 受信ページがブラウザで Firebase を初期化する | 公開してよい値（ページの中に入る） |
| VAPID 公開鍵 | 受信ページが通知用のトークンを取得する | 公開してよい値 |

所要時間は 15〜20 分ほど。

## この手順書の読み方

- 画面の名称は **「日本語の表示」（英語の表示）** の形で書く。
  - 英語の表示は Firebase 公式ドキュメントで確認したもの。
  - 日本語の表示は参考。Firebase の画面は頻繁に変わるため、少し違う言い方になっていることがある。見つからないときは英語の名称と、書いてある場所（アイコン・位置）で探す。
- 画面の言語は Google アカウントの言語設定に従う。英語で表示されている場合は、英語の名称をそのまま探せばよい。
- 【確認】と書いた箇所は、その画面で次へ進む前に見ておく点。

## 0. コンソールを開く

1. パソコンのブラウザ（Chrome 推奨）で https://console.firebase.google.com/ を開く。
2. Google アカウントでログインする。通知の送信元になるアカウントなので、個人用の Gmail アカウントを使う。
   - 会社や学校のアカウント（Google Workspace）だと、手順 4 の鍵の作成が組織のルールで禁止されていることがある。
3. 初めて使う場合は、「Firebase へようこそ」のような画面が出る。

## 1. プロジェクトを作る

1. 画面中央の **「Firebase プロジェクトを作成」または「プロジェクトを作成」（Create a project / Get started with a Firebase project）** を押す。
   - 既にプロジェクトがある場合は、プロジェクトの一覧の先頭にある **「プロジェクトを追加」（Add project）** のカード（`+` のアイコン）を押す。
2. **プロジェクト名**（project name）の入力欄に名前を入れる。例: `fcm-notify`
   - 入力欄の下に、自動で付く **プロジェクト ID**（例: `fcm-notify-1a2b3`）が小さく表示される。後から変えられないが、そのままでよい。
3. 利用規約の確認が出たら、チェックボックスにチェックを入れて **「続行」（Continue）** を押す。
4. 「Gemini in Firebase」（AI アシスタント）を有効にするか聞かれた場合は、オフのまま **「続行」（Continue）** を押す。
5. **Google アナリティクス**（Google Analytics）を有効にするか聞かれたら、スイッチを**オフ**にする。このアプリでは使わない。
6. **「プロジェクトを作成」（Create project）** を押す。
7. 「新しいプロジェクトの準備ができました」のような表示が出たら、**「続行」（Continue）** を押す。
8. プロジェクトの**概要ページ**（Project Overview）が開く。画面の左上にプロジェクト名が表示されている。

【確認】左上のプロジェクト名が、いま作ったものになっている。

## 2. Web アプリを登録して設定値を取る

### 2-1. 登録する

1. 概要ページの中央付近に、「アプリに Firebase を追加して利用を開始しましょう」のような文と、丸いアイコンが並んでいる。その中の **`</>` のアイコン（ウェブ / Web）** を押す。
   - アイコンが見当たらない場合（すでにアプリがあるとき）は、**「アプリを追加」（Add app）** を押してから `</>` を選ぶ。
2. 「ウェブアプリに Firebase を追加」の画面になる。
3. **アプリのニックネーム**（App nickname）の入力欄に名前を入れる。例: `fcm-notify-web`
   - 管理用の名前で、利用者には表示されない。
4. 入力欄の下の **「このアプリの Firebase Hosting も設定します」**（Also set up Firebase Hosting for this app）のチェックは**入れない**。
5. **「アプリを登録」（Register app）** を押す。

### 2-2. 設定値（firebaseConfig）を写す

1. 次の段階 **「Firebase SDK の追加」**（Add Firebase SDK）が表示される。
2. **「npm を使用する」と「`<script>` タグを使用する」**（Use npm / Use a `<script>` tag）の選択肢があるが、どちらでもよい。下に表示されるコードの中に、次のような部分がある。

   ```js
   const firebaseConfig = {
     apiKey: "AIza...",
     authDomain: "fcm-notify-1a2b3.firebaseapp.com",
     projectId: "fcm-notify-1a2b3",
     storageBucket: "fcm-notify-1a2b3.firebasestorage.app",
     messagingSenderId: "123456789012",
     appId: "1:123456789012:web:abcdef..."
   };
   ```

3. `{` から `}` までをコピーし、メモ帳などに貼る。
4. **「コンソールに進む」（Continue to console）** を押すと、概要ページに戻る。

### 2-3. JSON の形に直して保存する

コピーした内容は JavaScript の書き方なので、アプリが読める JSON の形に直す。

直す点:

- 左側の名前（`apiKey` など）を `"` で囲む。
- 最後の `}` の後ろの `;` は付けない。`const firebaseConfig =` も付けない。
- 最後の項目（`appId`）の後ろに `,` があれば消す。

直した結果（1 行でも複数行でもよい）:

```json
{
  "apiKey": "AIza...",
  "authDomain": "fcm-notify-1a2b3.firebaseapp.com",
  "projectId": "fcm-notify-1a2b3",
  "storageBucket": "fcm-notify-1a2b3.firebasestorage.app",
  "messagingSenderId": "123456789012",
  "appId": "1:123456789012:web:abcdef..."
}
```

これを `firebase-web-config.json` という名前で保存する。文字コードは UTF-8。

形が正しいかは、手元のターミナルで確認できる（エラーが出なければよい）。

```bash
jq . firebase-web-config.json
```

### 2-4. 後から同じ値を見るには

1. 左側のメニューの一番上にある **「プロジェクトの設定」（Project settings）** を開く。
   - 画面によっては、左上の **「プロジェクトの概要」（Project Overview）** の横にある**歯車のアイコン**を押し、出てきたメニューから **「プロジェクトの設定」** を選ぶ。
   - 左側のメニューが **「設定」（Settings）** という名前のこともある。
2. **「全般」（General）** タブを開く。
3. 下の方の **「マイアプリ」（Your apps）** に、登録したアプリ（`fcm-notify-web`）が出ている。
4. その中の **「SDK の設定と構成」（SDK setup and configuration）** で **「構成」（Config）** を選ぶと、`firebaseConfig` が表示される。

## 3. VAPID 鍵（ウェブプッシュ証明書）を作る

1. 手順 2-4 の 1 と同じ方法で **「プロジェクトの設定」（Project settings）** を開く。
2. 画面上部のタブから **「Cloud Messaging」** を選ぶ。（タブは「全般」「Cloud Messaging」「統合」「サービス アカウント」… と並んでいる）
3. **「Firebase Cloud Messaging API (V1)」** の欄を見る。
   - 【確認】**「有効」（Enabled）** と表示されていること。
   - **「無効」** の場合は、その欄の右にある **︙（縦の 3 点）** を押して、**「Google Cloud コンソールで API を管理」**（Manage API in Google Cloud Console）を選ぶ。開いた Google Cloud の画面で **「有効にする」（Enable）** を押し、Firebase の画面に戻って再読み込みする。
   - すぐ下にある「Cloud Messaging API（以前の API）」（Cloud Messaging API (Legacy)）は使わない。「無効」のままでよい。
4. 下へスクロールし、**「ウェブの構成」または「ウェブ設定」（Web configuration）** の欄を見つける。
5. その中の **「ウェブプッシュ証明書」（Web Push certificates）** で、**「鍵ペアを生成」（Generate key pair）** を押す。
6. 表の中に、**「鍵ペア」（Key pair）** の列に `B` で始まる長い文字列（80 文字以上）が表示される。右側には追加した日付が出る。
7. この文字列の右にあるコピーのアイコンを押すか、文字列を全部選んでコピーし、メモ帳に貼って保存する。これが `FCM_VAPID_KEY`。

【確認】コピーした文字列の前後に空白や改行が入っていない。

## 4. サービスアカウント鍵を作る

1. **「プロジェクトの設定」（Project settings）** を開き、タブから **「サービス アカウント」（Service accounts）** を選ぶ。
2. 左側に「Firebase Admin SDK」「データベースのシークレット」（Database secrets）などが並ぶ。**「Firebase Admin SDK」** が選ばれていることを確認する。
3. 画面に「Firebase サービス アカウント」として `firebase-adminsdk-xxxxx@fcm-notify-1a2b3.iam.gserviceaccount.com` のようなアドレスが表示されている。
4. 下の「Admin SDK 構成スニペット」（Node.js / Java / Python / Go の切り替えとコード）は**使わない**。
5. 一番下の **「新しい秘密鍵の生成」（Generate new private key）** を押す。
6. 「秘密鍵は安全に保管してください」のような確認画面が出る。**「キーを生成」（Generate key）** を押す。
7. ブラウザが JSON ファイルをダウンロードする。名前は `fcm-notify-1a2b3-firebase-adminsdk-xxxxx-1234567890.json` のような形。
8. ダウンロードしたファイルを `service-account.json` という名前に変え、「ダウンロード」フォルダから安全な場所（Git の管理外）へ移す。

注意:

- このファイルは**一度しかダウンロードできない**。なくしたら同じ手順で作り直し、古い鍵は削除する（[15-operations.md](15-operations.md) の「サービスアカウント鍵の交換」）。
- Git の管理下（このリポジトリの中など）に置かない。チャットやメールに貼らない。
- 手順 6 で「組織のポリシーにより鍵の作成が無効になっています」のような表示が出て作れない場合は、組織（Google Workspace）に属するプロジェクトになっている。個人の Gmail アカウントで手順 1 からやり直す。

## 5. 3 つが同じプロジェクトのものか確認する

ファイルをメモ帳などで開き、次の 2 つが同じ値であることを確かめる。

- `service-account.json` の `"project_id"` の値
- `firebase-web-config.json` の `"projectId"` の値

ターミナルでの確認例（2 行とも同じ文字列が出ればよい）:

```bash
jq -r .project_id service-account.json
jq -r .projectId firebase-web-config.json
```

違うプロジェクトの組み合わせだと、受信ページの購読が `SENDER_ID_MISMATCH` などのエラーで失敗する。

## 6. （任意）Web の API キーを使える場所を制限する

`apiKey` は公開される値だが、使える Web サイトを制限すると、他のサイトでの流用を防げる。
最初は飛ばし、[13-verify-codespaces.md](13-verify-codespaces.md) の検証が通ってから行ってもよい。

1. https://console.cloud.google.com/apis/credentials を開く。（Google Cloud コンソールの **「API とサービス」（APIs & Services）→「認証情報」（Credentials）**）
2. 画面上部のプロジェクト選択で、手順 1 で作ったプロジェクト（`fcm-notify`）が選ばれていることを確認する。違う場合は、押して選び直す。
3. **「API キー」（API Keys）** の一覧にある **「Browser key (auto created by Firebase)」** の名前を押す。
4. **「アプリケーションの制限」（Application restrictions）** で **「ウェブサイト」（Websites）** を選ぶ。
5. 下に出る **「ウェブサイトの制限」（Website restrictions）** で **「追加」（Add）** を押し、受信ページを置く場所を 1 つずつ登録する。
   - Codespaces で検証する間: `https://*.app.github.dev/*`
   - 本番: `https://<アカウント名>.sakura.ne.jp/*`（独自ドメインならそのドメイン）
6. 一番下の **「保存」（Save）** を押す。反映まで最大 5 分ほどかかる。
7. 制限を変えた後、受信ページの購読がまだ通ることを確認する。

## 完了の確認

手元に次の 3 つがそろっていれば、この手順は完了。

- [ ] `firebase-web-config.json`（`jq .` でエラーが出ない）
- [ ] VAPID 公開鍵の文字列（`B` で始まる）
- [ ] `service-account.json`（安全な場所にあり、Git の管理外）
- [ ] `project_id` と `projectId` が同じ

次は [12-secrets-config.md](12-secrets-config.md)。
