# Web プッシュ通知配信 導入と運用の手順書

Firebase の準備から、受信ページの公開、管理サーバーの起動、日々の運用までを順番に説明する。仕組みは [design.md](design.md)、要求は [requirements.md](requirements.md) にある。

- Firebase の画面の名前は **「日本語の表示」（英語の表示）** の形で書く。画面は変わることがある。見つからないときは、英語の名前と場所で探す。
- まずテスト用のプロジェクトで 2〜10 章を通し、うまくいったら本番用のプロジェクトで繰り返す。
- テスト用と本番用では、受信ページの URL と、管理サーバーのデータの保存先（`DATA_DIR`）を分ける。テスト用のデータが残ったまま本番用のサービスアカウント鍵に変えると、管理サーバーは起動しない。

## 1. 用意するもの

### 1-1. Firebase の 3 つ

最初に次の 3 つを用意する。取り方は右の章にある。

| 名前 | 見た目 | 公開してよいか | 取り方 |
|---|---|---|---|
| サービスアカウント鍵 | JSON ファイル | **公開してはいけない**。持っている人は、誰でも通知を送れる | 6 章 |
| Web アプリ設定 | `apiKey` などが並んだ数行の文字 | 公開してよい | 4 章 |
| VAPID 鍵 | `B` で始まる 80 文字以上の文字列 | 公開してよい | 5 章 |


以下は、3 つとも同じ Firebase プロジェクトのものを使用してください。

<details>
<summary>（例）Web アプリ設定（`firebaseConfig`）</summary>

Firebase コンソールの「プロジェクトの設定」→「全般」→「マイアプリ」で確認できます（操作手順は 4 章）。**JSON に似た JavaScript の設定オブジェクト**で、ダウンロード必須のファイルではありません。

```js
{
  apiKey: "AIzaSyEXAMPLE123456789",
  authDomain: "fcm-demo-123.firebaseapp.com",
  projectId: "fcm-demo-123",
  storageBucket: "fcm-demo-123.firebasestorage.app",
  messagingSenderId: "123456789012",
  appId: "1:123456789012:web:abcdef123456"
}
```

受信ページの `config.js` にある `firebase` に設定します。Web アプリ設定自体は公開可能ですが、セキュリティルールの設定は別途必要です。

</details>

<details>
<summary>（例）VAPID 公開鍵</summary>

Firebase コンソールの「プロジェクトの設定」→「Cloud Messaging」→「ウェブプッシュ証明書」で取得します（5 章）。**1 行の文字列**で、通常はファイルではありません。

```text
BEXAMPLE123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdefghijk
```

受信ページの `config.js` にある `vapidKey` に設定します。公開鍵は公開可能です。例示した文字列は実際の鍵として使用できません。

</details>

<details>
<summary>（例）サービスアカウント鍵（JSON ファイル）</summary>

Firebase コンソールの「プロジェクトの設定」→「サービス アカウント」→「新しい秘密鍵の生成」でダウンロードします（6 章）。

```json
{
  "type": "service_account",
  "project_id": "fcm-demo-123",
  "private_key_id": "EXAMPLE_KEY_ID",
  "private_key": "-----BEGIN PRIVATE KEY-----\nEXAMPLE_PRIVATE_KEY_DATA\n-----END PRIVATE KEY-----\n",
  "client_email": "firebase-adminsdk-example@fcm-demo-123.iam.gserviceaccount.com",
  "client_id": "123456789012345678901",
  "auth_uri": "https://accounts.google.com/o/oauth2/auth",
  "token_uri": "https://oauth2.googleapis.com/token",
  "auth_provider_x509_cert_url": "https://www.googleapis.com/oauth2/v1/certs"
}
```

実際に取得したファイルを `service-account.json` に改名し、Git 管理外の安全な場所に保存します。管理サーバーの `config.ini` の `FCM_SERVICE_ACCOUNT_JSON_FILE` に**そのファイルのパス**を指定します。秘密鍵は公開・共有しないでください。

> **設定先の注意：** この手順書の構成では、Web アプリ設定と VAPID 公開鍵は `config.js`、サービスアカウント鍵は JSON ファイルと `config.ini` で扱います。`.env` に 3 つをまとめて記述する方式ではありません。

</details>

### 1-2. 置く場所

| 名前 | 使う側 | 書くファイル | 項目 |
|---|---|---|---|
| サービスアカウント鍵 | 管理サーバー | ファイルのまま置き、`config.ini` に場所を書く | `FCM_SERVICE_ACCOUNT_JSON_FILE` |
| Web アプリ設定 | 受信ページ | `config.js` | `firebase` |
| VAPID 鍵 | 受信ページ | `config.js` | `vapidKey` |

**3 つとも、同じ Firebase プロジェクトのものを使う。** 本番用とテスト用を混ぜると、登録できても届かない。

### 1-3. 動かす場所

| 対象 | 必要なもの |
|---|---|
| 受信ページ | 静的ファイルを HTTPS で公開できる場所。プログラムが動かなくてよい |
| 管理サーバー | Java 17。Tomcat に置く場合は Tomcat 9。外部から接続できない場所に置く |
| 管理サーバーからの接続 | `fcm.googleapis.com`、`firestore.googleapis.com`、`oauth2.googleapis.com` の 443 番。ファイアウォールなどで許可しておく |

### 1-4. 配布物

用途ごとに zip が分かれている。**先にダウンロードして展開しておく。** 3 章以降で、中のファイルを使う。管理サーバーは、起動方法に合わせてどちらか 1 つを使う。

ダウンロードする場所は、GitHub の **「Releases」**。まだ何もないときは、13-1 の手順で作る。

| 用途 | ファイル | 中身 |
|---|---|---|
| 受信ページ | `fcm-notify-site-バージョン.zip` | 公開するファイル一式 |
| 管理サーバー（単独起動） | `fcm-notify-admin-standalone-バージョン.zip` | `fcm-notify-admin.war`、`config.sample.ini`、`topics.json`、`fcm-notify.service` |
| 管理サーバー（Tomcat 9） | `fcm-notify-admin-tomcat-バージョン.zip` | `fcm-notify-admin.war`、`config.sample.ini`、`topics.json`、`setenv.sh` |
| Firebase | `fcm-notify-firebase-バージョン.zip` | `firestore.rules`（Firestore のセキュリティルール） |

## 2. Firebase プロジェクトを作る

1 回目はテスト用を作る。本番用は、テスト用で 10 章まで確かめた後に、同じ手順で作る。

### 2-1. コンソールを開く

1. パソコンのブラウザ（Chrome 推奨）で https://console.firebase.google.com/ を開く。
2. Google アカウントでログインする。通知の送信元になるアカウントなので、個人用の Gmail アカウントを使う。
   - 会社や学校のアカウント（Google Workspace）だと、6 章の鍵の作成が組織のルールで禁止されていることがある。
3. 初めて使う場合は、「Firebase へようこそ」のような画面が出る。

### 2-2. プロジェクトを作る

1. 画面中央の **「Firebase プロジェクトを作成」または「プロジェクトを作成」（Create a project / Get started with a Firebase project）** を押す。
   - 既にプロジェクトがある場合は、プロジェクトの一覧の先頭にある **「プロジェクトを追加」（Add project）** のカード（`+` のアイコン）を押す。
2. **プロジェクト名**（project name）の入力欄に名前を入れる。例: テスト用は `fcm-notify-test`、本番用は `fcm-notify`
   - 入力欄の下に、自動で付く **プロジェクト ID**（例: `fcm-notify-1a2b3`）が小さく表示される。後から変えられないが、そのままでよい。
3. 利用規約の確認が出たら、チェックボックスにチェックを入れて **「続行」（Continue）** を押す。
4. 「Gemini in Firebase」（AI アシスタント）を有効にするか聞かれた場合は、オフのまま **「続行」（Continue）** を押す。
5. **Google アナリティクス**（Google Analytics）を有効にするか聞かれたら、スイッチを**オフ**にする。このアプリでは使わない。
6. **「プロジェクトを作成」（Create project）** を押す。
7. 「新しいプロジェクトの準備ができました」のような表示が出たら、**「続行」（Continue）** を押す。
8. プロジェクトの**概要ページ**（Project Overview）が開く。画面の左上にプロジェクト名が表示されている。

【確認】左上のプロジェクト名が、いま作ったものになっている。

料金プランは「Spark」のままにする。変更は要らない。

## 3. Firestore を用意する

登録内容を保存する場所を作り、セキュリティルールを設定する。

### 3-1. データベースを作る

1. 左側のメニューから **「Firestore Database」** を開く。見つからないときは **「構築」（Build）** の中、または **「すべてのプロダクト」（All products）** を探す。
2. **「データベースの作成」（Create database）** を押す。
3. エディションを選ぶ画面が出たら **「Standard」** を選ぶ。
4. **データベース ID** は `(default)` のままにする。変えると動かない。
5. **ロケーション**（Location）は `asia-northeast1 (Tokyo)` を選ぶ。**後から変えられない。**
6. **「本番環境モードで開始する」（Start in production mode）** を選ぶ。
7. **「作成」（Create）** を押し、終わるまで待つ。

### 3-2. セキュリティルールを設定する

1. Firestore Database の画面で **「ルール」（Rules）** タブを開く。
2. 表示されている内容をすべて消し、配布物（1-4）の `firestore.rules` の中身をすべて貼り付ける。
3. **「公開」（Publish）** を押す。

【確認】「ルール」タブに `match /registrations/{id}` の行がある。この設定を忘れると、受信ページで「保存できませんでした」と表示される。

## 4. Web アプリ設定を取る

### 4-1. 登録する

1. 概要ページの中央付近に、「アプリに Firebase を追加して利用を開始しましょう」のような文と、丸いアイコンが並んでいる。その中の **`</>` のアイコン（ウェブ / Web）** を押す。
   - アイコンが見当たらない場合（すでにアプリがあるとき）は、**「アプリを追加」（Add app）** を押してから `</>` を選ぶ。
2. 「ウェブアプリに Firebase を追加」の画面になる。
3. **アプリのニックネーム**（App nickname）の入力欄に名前を入れる。例: `fcm-notify-web`
   - 管理用の名前で、利用者には表示されない。
4. 入力欄の下の **「このアプリの Firebase Hosting も設定します」**（Also set up Firebase Hosting for this app）のチェックは**入れない**。
5. **「アプリを登録」（Register app）** を押す。

### 4-2. 設定値を写す

1. 次の段階 **「Firebase SDK の追加」**（Add Firebase SDK）に、次のような部分が表示される。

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

2. `{` から `}` までをコピーし、受信ページの配布物（1-4）にある `config.js` の `firebase: null` の `null` と置き換える。`const firebaseConfig =` と最後の `;` は写さない。
3. **「コンソールに進む」（Continue to console）** を押す。

`config.js` は次の形になる。

```js
self.FCM_NOTIFY_CONFIG = {
  firebase: {
    apiKey: "AIza...",
    authDomain: "fcm-notify-1a2b3.firebaseapp.com",
    projectId: "fcm-notify-1a2b3",
    storageBucket: "fcm-notify-1a2b3.firebasestorage.app",
    messagingSenderId: "123456789012",
    appId: "1:123456789012:web:abcdef..."
  },
  vapidKey: "B...",

  siteName: "〇〇商店からのお知らせ",
  description: "",
  contact: "",
};
```

### 4-3. 後から同じ値を見るには

1. 左側のメニューの一番上にある **「プロジェクトの設定」（Project settings）** を開く。
   - 画面によっては、左上の **「プロジェクトの概要」（Project Overview）** の横にある**歯車のアイコン**を押し、出てきたメニューから **「プロジェクトの設定」** を選ぶ。
   - 左側のメニューが **「設定」（Settings）** という名前のこともある。
2. **「全般」（General）** タブを開く。
3. 下の方の **「マイアプリ」（Your apps）** に、登録したアプリ（`fcm-notify-web`）が出ている。
4. その中の **「SDK の設定と構成」（SDK setup and configuration）** で **「構成」（Config）** を選ぶと、`firebaseConfig` が表示される。

## 5. VAPID 鍵を取る

1. 4-3 の 1 と同じ方法で **「プロジェクトの設定」（Project settings）** を開く。
2. 画面上部のタブから **「Cloud Messaging」** を選ぶ。（タブは「全般」「Cloud Messaging」「統合」「サービス アカウント」… と並んでいる）
3. **「Firebase Cloud Messaging API (V1)」** の欄を見る。
   - 【確認】**「有効」（Enabled）** と表示されていること。
   - **「無効」** の場合は、その欄の右にある **︙（縦の 3 点）** を押して、**「Google Cloud コンソールで API を管理」**（Manage API in Google Cloud Console）を選ぶ。開いた Google Cloud の画面で **「有効にする」（Enable）** を押し、Firebase の画面に戻って再読み込みする。
   - すぐ下にある「Cloud Messaging API（以前の API）」（Cloud Messaging API (Legacy)）は使わない。「無効」のままでよい。
4. 下へスクロールし、**「ウェブの構成」または「ウェブ設定」（Web configuration）** の欄を見つける。
5. その中の **「ウェブプッシュ証明書」（Web Push certificates）** で、**「鍵ペアを生成」（Generate key pair）** を押す。
6. 表の中に、**「鍵ペア」（Key pair）** の列に `B` で始まる長い文字列（80 文字以上）が表示される。右側には追加した日付が出る。
7. この文字列の右にあるコピーのアイコンを押すか、文字列を全部選んでコピーし、`config.js` の `vapidKey` の `"` と `"` の間に貼る。

【確認】コピーした文字列の前後に空白や改行が入っていない。

## 6. サービスアカウント鍵を取る

1. **「プロジェクトの設定」（Project settings）** を開き、タブから **「サービス アカウント」（Service accounts）** を選ぶ。
2. 左側に「Firebase Admin SDK」「データベースのシークレット」（Database secrets）などが並ぶ。**「Firebase Admin SDK」** が選ばれていることを確認する。
3. 画面に「Firebase サービス アカウント」として `firebase-adminsdk-xxxxx@fcm-notify-1a2b3.iam.gserviceaccount.com` のようなアドレスが表示されている。
4. 下の「Admin SDK 構成スニペット」（Node.js / Java / Python / Go の切り替えとコード）は**使わない**。
5. 一番下の **「新しい秘密鍵の生成」（Generate new private key）** を押す。画面では「秘密鍵」と呼ばれているが、これがサービスアカウント鍵。
6. 「秘密鍵は安全に保管してください」のような確認画面が出る。**「キーを生成」（Generate key）** を押す。
7. ブラウザが JSON ファイルをダウンロードする。名前は `fcm-notify-1a2b3-firebase-adminsdk-xxxxx-1234567890.json` のような形。
8. ダウンロードしたファイルを `service-account.json` という名前に変え、「ダウンロード」フォルダから安全な場所（Git の管理外）へ移す。

注意:

- このファイルは**一度しかダウンロードできない**。なくしたら作り直し、古い鍵は削除する（11-4）。
- Git で管理しているフォルダに置かない。チャットやメールに貼らない。受信ページのフォルダにも置かない。
- 「組織のポリシーにより鍵の作成が無効になっています」のような表示が出て作れないときは、個人の Google アカウントでプロジェクトを作り直す。

【確認】`service-account.json` の `"project_id"` と、`config.js` の `projectId` が同じ値になっている。

## 7. トピックを決める

`topics.json` に、利用者が選べる通知の種類を書く。**同じ内容のファイルを、受信ページと管理サーバーの両方に置く。**

```json
[
  { "id": "news", "name": "お知らせ", "description": "営業日や店舗からの連絡" },
  { "id": "maintenance", "name": "メンテナンス", "description": "計画停止の予定" }
]
```

| 項目 | 内容 | 後から変えてよいか |
|---|---|---|
| `id` | 内部キー。英数字と `-` `_` `.` `~` `%`。利用者には見えない | **変えない**。変えると、登録済みの人に届かなくなる |
| `name` | 利用者と管理者に見える名前 | よい |
| `description` | 利用者に見える短い説明。空でもよい | よい |

書いた順に並ぶ。100 個まで書ける。最後の `}` の後ろに `,` を付けない。

## 8. 受信ページを公開する

1. 受信ページの配布物を展開したフォルダを開く（1-4）。
2. `config.js` に Web アプリ設定（4 章）と VAPID 鍵（5 章）が入っていることを確かめ、表示する文字を書く。

   | 項目 | 内容 |
   |---|---|
   | `siteName` | 見出しに出す運営者名 |
   | `description` | 冒頭に出す説明。空なら出ない |
   | `contact` | 問い合わせ先。空なら出ない |

3. `topics.json` を書き換える（7 章）。
4. `manifest.webmanifest` の `name` と `short_name` を、運営者名に書き換える。iPhone・iPad のホーム画面に出る名前になる。`short_name` は 12 文字以内がよい。
5. アイコンを変えるときは、`icons` フォルダの 3 つの画像を同じ名前・同じ大きさで置き換える。
6. フォルダの中身をすべて、HTTPS で公開する場所に置く。サイトの一番上でも、`https://example.com/notify/` のような下の階層でもよい。

【確認】スマホやパソコンで受信ページを開くと、`topics.json` に書いた種類が並ぶ。「受け付けを停止しています」と出るときは、`config.js` の `firebase` か `vapidKey` が空になっている。

公開した後は URL を変えない。変えると、利用者全員が登録し直すことになる。

## 9. 管理サーバーを動かす

### 9-1. ファイルを置く

次は Linux に置く例。場所は変えてよい。

先に、管理サーバーを動かすユーザーとフォルダを作る。Tomcat に置くときは、ユーザーは作らず、この章の `fcm-notify` というユーザー名を Tomcat を動かしているユーザーに読み替える。

```bash
sudo useradd --system --shell /usr/sbin/nologin fcm-notify
sudo mkdir -p /opt/fcm-notify /etc/fcm-notify /var/lib/fcm-notify
```

次の場所にファイルを置く。

| 置く場所 | 内容 |
|---|---|
| `/opt/fcm-notify/fcm-notify-admin.war` | 管理サーバー（単独起動のとき） |
| `/etc/fcm-notify/config.ini` | `config.sample.ini` をコピーして書き換える |
| `/etc/fcm-notify/service-account.json` | サービスアカウント鍵 |
| `/etc/fcm-notify/topics.json` | 受信ページに置いたものと同じファイル |
| `/var/lib/fcm-notify/` | データの保存先。空のままにしておく |

`config.ini` と `service-account.json` は、管理サーバーを動かすユーザーだけが読めるようにする。`/var/lib/fcm-notify/` は、同じユーザーが書き込めるようにする。

```bash
sudo chown fcm-notify /etc/fcm-notify/config.ini /etc/fcm-notify/service-account.json /var/lib/fcm-notify
sudo chmod 600 /etc/fcm-notify/config.ini /etc/fcm-notify/service-account.json
sudo chmod 700 /var/lib/fcm-notify
```

### 9-2. 設定を書く

`config.ini` の次の 4 つを、自分の環境に合わせる。ほかの項目は初期値のままで動く。

| 項目 | 内容 |
|---|---|
| `APP_ORIGIN` | 管理者がブラウザで開く管理画面の URL。`https://` から書き、最後に `/` を付けない |
| `DATA_DIR` | データの保存先 |
| `TOPICS_FILE` | `topics.json` の場所 |
| `FCM_SERVICE_ACCOUNT_JSON_FILE` | サービスアカウント鍵の場所 |

パスキーは HTTPS でないと使えない（同じパソコンの `http://localhost` だけは例外）。管理サーバーの前に HTTPS を受けるサーバーを置くか、Tomcat に証明書を設定する。

### 9-3. 単独で起動する

```bash
FCM_NOTIFY_CONFIG=/etc/fcm-notify/config.ini PORT=8080 java -jar /opt/fcm-notify/fcm-notify-admin.war
```

サーバーの起動時に自動で動かすには、配布物の `fcm-notify.service` を `/etc/systemd/system/` に置く。ファイルを置く場所やユーザー名を変えたときは、中の記載も合わせる。

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now fcm-notify
```

### 9-4. Tomcat 9 に置く

1. 配布物の `setenv.sh` を、Tomcat の `bin` フォルダに置く。`bin/setenv.sh` が既にあるときは、次の行を書き足す。

   ```bash
   export CATALINA_OPTS="$CATALINA_OPTS -DFCM_NOTIFY_CONFIG=/etc/fcm-notify/config.ini"
   ```

2. `fcm-notify-admin.war` を、使いたい URL に合わせた名前で `webapps` フォルダに置く。

   | ファイル名 | URL |
   |---|---|
   | `ROOT.war` | `https://admin.example.com/` |
   | `notify.war` | `https://admin.example.com/notify/` |

3. Tomcat を起動し直す。

`APP_ORIGIN` には、どちらの場合も `https://admin.example.com` のように、ホスト名（とポート番号）までを書く。

Tomcat を 2 台以上で同時に動かさない。データの保存先を共有できない。

### 9-5. 起動を確かめる

ログに次の 2 行が出ていれば起動している。

```text
[start] Firebase: fcm-notify-1a2b3、トピック: 2 個
[auth] 管理画面: https://admin.example.com、登録済みのパスキー: 0 個
```

「MOCK」と出ているときは、サービスアカウント鍵が設定されていない。「設定 〇〇 に誤りがあります」と出て止まったときは、その項目を直す。

### 9-6. 最初のログイン

1. 管理画面を開く。
2. ログインする。
   - `ADMIN_PASS` を書いたとき: そのパスワードを入力する。
   - 空のとき: ログの「ワンタイムパスワード:」の後ろの 6 桁を入力する。15 分を過ぎたら「発行する」を押し、もう一度ログを見る。
3. 画面の一番下の「ログイン状態」で名前を入力し、**「パスキーを登録」** を押す。次からはパスキーで入れる。

管理者が複数いるときは、それぞれのパソコンやスマホで 1〜3 を行う。ワンタイムパスワードは 1 回しか使えず、自動で出るのはパスキーが 1 個もないときの起動時だけなので、2 人目からは「発行する」を押してからログを見る。

## 10. 本番の前に確かめる

テスト用のプロジェクトで、次をすべて確かめる。自動テストでは確かめられない部分なので、省略しない。4 のために、`topics.json` にはトピックを 2 つ以上書いておく。

| 番号 | すること | 正しい結果 |
|---|---|---|
| 1 | パソコンか Android で受信ページを開き、1 種類を選んで登録する | 「受け取り中です」と出る |
| 2 | 管理画面を開く | 選んだ種類の登録端末数が 1 台になる。「取り込めていません」と出ない |
| 3 | その種類に配信する | 受信ページを閉じた状態で通知が届く |
| 4 | 別の種類に配信する | 届かない |
| 5 | 受信ページですべてオフにして保存し、もう一度配信する | 届かない。登録端末数が減る |
| 6 | iPhone か iPad で受信ページを開き、案内のとおりに登録して配信する | 届く |
| 7 | 管理サーバーを起動し直す | ログインしたままで、履歴と登録端末数が残っている |

2 で権限のエラー（`PERMISSION_DENIED`）が出たときは、12 章を見る。

## 11. 日々の運用

### 11-1. 利用者への案内

- 受信ページの URL か QR コードを伝える。
- **1 日に新しく登録する端末が 20,000 台を超えないように、日を分けて案内する。** 超えると、その日の残りは登録も変更もできない。上限は日本時間の 17 時ごろ（アメリカの夏時間の間は 16 時ごろ）に戻る。
- 端末に届いたかどうかは確かめられない。期限のある大切なお知らせは、ほかの方法と組み合わせる。

### 11-2. トピックを増やす・やめる

1. `topics.json` を書き換える。
2. 受信ページと管理サーバーの両方に、同じファイルを置く。
3. 管理サーバーを起動し直す。

一覧から消したトピックは、受信ページにも管理画面にも出なくなり、配信できなくなる。同じ内部キーで戻すと、前に登録していた人にまた届く。**別の用途に同じ内部キーを使わない。**

### 11-3. バックアップと復元

1 日 1 回、`DATA_DIR` の `backup` フォルダに `fcm-notify-日付.zip` ができる。新しいものから 7 個を残す（`BACKUP_KEEP`）。別の場所にも写しておく。この zip にはパスキーの情報と端末の宛先が入っているため、公開しない。

戻す手順:

1. 管理サーバーを止める。
2. `DATA_DIR` の `fcm-notify.mv.db` と `auth-state.json` を、別の場所に移す。
3. zip を `DATA_DIR` に展開する。2 つのファイルの持ち主を、管理サーバーを動かすユーザーにする。
4. 管理サーバーを起動する。バックアップの後に変わった登録内容は、自動で取り込まれる。

**30 日より古いバックアップは使わない。** その間に停止した人の情報が Firestore から消えていて、停止した人に届いてしまう。

バックアップがなく登録内容を失ったときは、`DATA_DIR` を空にして起動すると、Firestore からすべて読み直す。5 万台あると 1 日の読み取りの上限に達し、終わるまで 2 日かかる。配信履歴とパスキーは戻らない。

### 11-4. サービスアカウント鍵を交換する

漏れたおそれがあるときは、すぐに行う。

1. 6 章の手順で、新しい鍵を作る。
2. 管理サーバーの `service-account.json` を置き換え、起動し直す。
3. 管理画面を開き、「取り込めていません」と出ないことを確かめる。
4. https://console.cloud.google.com/iam-admin/serviceaccounts を開き、`firebase-adminsdk` で始まるアカウントの **「鍵」（Keys）** タブで、古い鍵を削除する。

### 11-5. 新しいバージョンにする

1. バックアップを別の場所に写す。
2. 管理サーバーは、WAR を置き換えて起動し直す。
3. 受信ページは、`config.js`、`topics.json`、`manifest.webmanifest`、`icons` を残し、ほかのファイルを置き換える。

### 11-6. 使用量を見る

Firebase コンソールの **「Firestore Database」→「使用量」（Usage）** で、その日の読み取り・書き込みの回数を見られる。

### 11-7. API キーを使えるサイトを制限する（任意）

Web アプリ設定の `apiKey` は公開される値だが、使えるサイトを受信ページだけに制限できる。

1. https://console.cloud.google.com/apis/credentials を開き、上部でプロジェクトを選ぶ。
2. **「API キー」（API Keys）** の一覧にある **「Browser key (auto created by Firebase)」** を押す。
3. **「アプリケーションの制限」（Application restrictions）** で **「ウェブサイト」（Websites）** を選び、`https://example.com/*` のように受信ページの URL を追加する。
4. **「保存」（Save）** を押す。反映まで 5 分ほどかかる。
5. 受信ページで登録と停止ができることを確かめる。

## 12. 困ったとき

### 利用者

| 起きること | 見るところ |
|---|---|
| 「現在、通知の受け付けを停止しています」 | `config.js` の `firebase` と `vapidKey` |
| 「保存できませんでした」（エラーコード `firestore-403`） | Firestore のセキュリティルール（3-2）。API キーの制限（11-7） |
| 「保存できませんでした」（エラーコード `firestore-404`） | Firestore のデータベースを作ったか（3-1）。`config.js` の `projectId` |
| 「登録が混み合っています」 | 1 日の書き込みの上限。日本時間の 17 時ごろに戻る |
| 「このページからの通知がブロックされています」 | 画面の案内のとおりに、通知を「許可」に変える |
| 登録したのに届かない | 端末の「おやすみモード」、省電力、ブラウザの通知の設定 |

### 管理者

| 起きること | 見るところ |
|---|---|
| 「取り込めていません」に `PERMISSION_DENIED` | ① 5 章の「Firebase Cloud Messaging API (V1)」が有効か。② サービスアカウント鍵が正しいプロジェクトのものか。③ どちらも正しければ、https://console.cloud.google.com/iam-admin/iam で、`firebase-adminsdk` で始まるアカウントに **「Firebase Cloud Messaging API 管理者」** と **「Cloud Datastore ユーザー」** の役割を追加する |
| 「取り込めていません」に `NOT_FOUND` | Firestore のデータベースを作ったか（3-1） |
| 「取り込めていません」に `RESOURCE_EXHAUSTED` | 1 日の読み取りの上限。日本時間の 17 時ごろに戻る |
| 「取り込めていません」に `ConnectException` など通信の失敗 | 3 つの接続先への 443 番の接続が許可されているか（1-3） |
| 登録端末数が 0 のまま | 受信ページと管理サーバーが、同じプロジェクトを使っているか。`topics.json` の `id` が両方で同じか |
| パスキーでログインできない | `APP_ORIGIN` が、ブラウザで開いている URL と同じか |
| パスキーをなくした | `ADMIN_PASS` かワンタイムパスワードでログインし、新しいパスキーを登録して、なくしたものを削除する。`OTP_DELIVERY=none` にしているときは `log` に戻して起動し直す |
| 「結果不明」の履歴 | 届いている可能性がある。端末で確かめてから送り直す |

## 13. リリースと開発

### 13-1. 配布物を作る

GitHub Actions を手動で実行して作る。

| 名前 | 使う場面 | 結果 |
|---|---|---|
| **Build: fcm-notify** | 試しに作る。用途を 1 つだけ選んで作ることもできる | 実行結果の画面の **「Artifacts」** に並ぶ。30 日で消える。ファイル名には、バージョンの代わりにコミットの番号が付く |
| **Release: fcm-notify** | 正式に公開する。すべての用途を作る | **「Releases」** に、バージョン付きで残る |

1. GitHub の **「Actions」** タブを開く。
2. 左の一覧から、上の表の名前を選ぶ。
3. **「Run workflow」** を押し、用途（Build）またはバージョン（Release。例: `2.0.0`）を入れて実行する。

手元で作るときは `bash fcm-notify/scripts/package.sh 2.0.0` を実行する。`fcm-notify/dist/` にできる。

### 13-2. 手元の Docker と Codespaces で動かす

```bash
bash fcm-notify/scripts/start.sh
```

| 対象 | 手元 | Codespaces |
|---|---|---|
| 受信ページ | http://localhost:8090/ | 8090 番のポート。起動時に公開される |
| 管理画面 | http://localhost:8091/ | 8091 番のポート。非公開のまま |

Firebase の 3 つの値は `fcm-notify/.env` に書く（見本は `.env.example`）。Codespaces では、リポジトリの **「Settings」→「Secrets and variables」→「Codespaces」** に、次の名前で登録する。

| 名前 | 内容 |
|---|---|
| `FCM_SERVICE_ACCOUNT_JSON` | サービスアカウント鍵の中身。1 行にする |
| `FIREBASE_WEB_CONFIG` | Web アプリ設定の `{` から `}` まで。1 行にする |
| `FCM_VAPID_KEY` | VAPID 鍵 |

何も設定しないと、受信ページは受け付け停止中、管理サーバーは MOCK（送信せず履歴だけ）で動く。

### 13-3. 自動テスト

Docker だけで動く。Firebase には接続しない。

```bash
bash fcm-notify/tests/run.sh               # 単独起動
bash fcm-notify/tests/run.sh admin-tomcat  # Tomcat 9
```
