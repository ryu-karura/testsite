# 02 管理サイト設計（Digest 認証）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証）

## 1. 概要

- 公開サイトと同一アプリ・同一ドメインの **別 URL パス** `🔴［重要: 例 /admin ］` で提供。
- **HTTP Digest 認証**（RFC 7616）で保護する。

## 2. Digest 認証の実装方式

| 方式 | 内容 | 長所 | 短所 |
|---|---|---|---|
| A. Spring Security（採用案） | `DigestAuthenticationFilter` + `DigestAuthenticationEntryPoint` を `/admin/**` に適用 | アプリ内完結・テストしやすい | MD5 のみ。パスワードを平文 or HA1 で保持する必要 |
| B. Apache httpd 前段 | `mod_auth_digest` + `htdigest` ファイル | 実績・設定のみ | コンテナ追加・Caddy と二段 |
| C. nginx | 標準では非対応（サードパーティモジュール要） | — | 非推奨 |

採用: `🟡［TBD: 例 A ］`

> [!CAUTION]
> 🔴 **重要（Digest 認証の性質）**
> - Digest 認証はサーバ側で **平文パスワード または HA1 = MD5(user:realm:password)** を保持する必要がある（bcrypt 等のハッシュは使えない）。
>   保存形式: `🔴［重要: 例 HA1 を secrets ファイルに保存し、passwordAlreadyEncoded=true ］`
> - Digest 認証は通信路を暗号化しない。**HTTPS 必須**。
> - realm を変更すると HA1 が全て無効になる。realm: `🔴［重要: 例 fcm-admin ］`
> - Spring Security の Digest サポートは非推奨扱い（deprecated）の可能性: `🔵［要検証: 使用バージョンでの状態］`

### 2.1 Spring Security 設定（案）

```java
@Bean
@Order(1)
SecurityFilterChain adminChain(HttpSecurity http, UserDetailsService admins) throws Exception {
    var entryPoint = new DigestAuthenticationEntryPoint();
    entryPoint.setRealmName("fcm-admin");               // 🔴 realm
    entryPoint.setKey("🔴 TBD: nonce 用キー（secrets から）");
    entryPoint.setNonceValiditySeconds(300);            // 🟡 TBD

    var filter = new DigestAuthenticationFilter();
    filter.setUserDetailsService(admins);
    filter.setAuthenticationEntryPoint(entryPoint);
    filter.setPasswordAlreadyEncoded(true);             // HA1 保存時

    return http
        .securityMatcher("/admin/**")
        .authorizeHttpRequests(a -> a.anyRequest().hasRole("ADMIN"))
        .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
        .addFilter(filter)
        .csrf(Customizer.withDefaults())               // 🔴 管理画面の POST は CSRF 保護
        .build();
}

@Bean
@Order(2)
SecurityFilterChain publicChain(HttpSecurity http) throws Exception {
    return http
        .authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .csrf(c -> c.ignoringRequestMatchers("/api/**")) // 🟡 TBD: 公開APIのCSRF方針
        .build();
}
```

### 2.2 管理者アカウント

| 項目 | 値 |
|---|---|
| 管理者ユーザ名 | `🔴［重要: 例 admin ］` |
| パスワード | `🔴［重要: 16 文字以上ランダム。secrets/admin-users.txt に HA1 で保存］` |
| 複数管理者 | `🟡［TBD: 例 ファイルに複数行で定義 user:realm:HA1 ］` |
| ロックアウト | `🟡［TBD: 例 IP 毎 5 回失敗で 10 分ブロック ］` |

## 3. 機能一覧

| No | 画面 / 機能 | パス | 内容 |
|---|---|---|---|
| A1 | ダッシュボード | `/admin` | チャネル毎の購読数、直近送信結果 |
| A2 | チャネル一覧・登録・編集・削除 | `/admin/channels` | ID・表示名・説明・有効/無効・並び順 |
| A3 | 購読者一覧 | `/admin/subscriptions` | clientId・トークン（先頭/末尾のみ表示）・チャネル・登録日時・最終更新・UA |
| A4 | 購読削除 | `/admin/subscriptions/{id}` | 個別削除・選択一括削除 |
| A5 | 通知送信 | `/admin/send` | チャネル宛 / 個別トークン宛。タイトル・本文・URL・アイコン |
| A6 | 送信履歴 | `/admin/history` | 送信日時・宛先・成功数・失敗数・失敗理由 |
| A7 | 無効トークン掃除 | `/admin/maintenance` | 送信失敗（`UNREGISTERED` 等）トークンの一括削除 |

> [!WARNING]
> 🟡 **あとで設計**
> - A5 で予約送信を持つか: `🟡［TBD: 例 持たない ］`
> - A3 の検索条件・ページング件数: `🟡［TBD: 例 チャネル・登録日で絞込、50 件/頁 ］`
> - 監査ログ（誰が何をしたか）: `🟡［TBD: 例 admin_audit テーブルに記録 ］`

> [!CAUTION]
> 🔴 **重要**
> - FCM トークンは個人の端末宛先。画面表示・ログ出力ではマスクする（例: `abcd…1234`）。
> - 送信ボタンは二重送信防止（POST 後リダイレクト + ボタン無効化）。
> - チャネル削除時の購読データの扱い: `🔴［重要: 例 論理削除。購読は残すが送信対象外 ］`

## 4. 画面遷移

```mermaid
flowchart LR
  D["A1 ダッシュボード"] --> C["A2 チャネル"]
  D --> S["A3 購読者"]
  D --> P["A5 通知送信"]
  D --> H["A6 送信履歴"]
  D --> M["A7 メンテナンス"]
  S --> SD["A4 購読削除"]
  C --> P
  P --> H
```

## 5. 非機能

| 項目 | 方針 |
|---|---|
| 通信 | HTTPS のみ |
| アクセス元制限 | `🟡［TBD: 例 Caddy で /admin を特定 IP のみ許可 ］` |
| セッション | Digest はリクエスト毎認証。ログアウトはブラウザ依存のため「ブラウザを閉じる」と案内 |
| ログ | 認証失敗を WARN 出力（ユーザ名・IP） |
