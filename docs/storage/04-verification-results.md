# 04 検証結果（ストレージ）

凡例: [docs/00-legend.md](../00-legend.md)（🔴重要 / 🟡あとで設計 / 🔵要検証 / ✅検証済）

## 1. 環境

| 項目 | 値 |
|---|---|
| 実施日 | 2026-12-10 |
| RustFS | 1.0.7（commit 03c8a17、2026-11-26 ビルド） |
| rclone | 1.76.1 |
| Docker Engine | 29.9.3 |
| クライアント | Java 21 テストアプリ（別 compose）、補助に curl / Python ftplib |

## 2. Java テストアプリ結果（最終）

`OK=62 NG=2`（TEST_LARGE_MB=10 / 100 の両方で同じ）

| ステップ | https | ftp | ftps | sftp |
|---|---|---|---|---|
| 01 接続 | ✅ | ✅ | ✅ | ✅ |
| 02 バケット作成 | ✅ | ✅ | ✅ | ✅ |
| 03 空フォルダ作成（S3 にマーカー） | ✅ | ❌ | ❌ | ✅ |
| 04 アップロード（S3 即時反映） | ✅ | ✅ | ✅ | ✅ |
| 05 ダウンロード SHA-256 一致 | ✅ | ✅ | ✅ | ✅ |
| 06 一覧 | ✅ | ✅ | ✅ | ✅ |
| 07 削除 | ✅ | ✅ | ✅ | ✅ |
| 11 相互: put → S3 get | — | ✅ | ✅ | ✅ |
| 12 相互: S3 put → get | — | ✅ | ✅ | ✅ |
| 13 相互: S3 マーカーが見える | — | ✅ | ✅ | ✅ |

NG 2 件は RustFS FTP/FTPS の仕様（MKD でマーカーを作らない）。テストは「空フォルダが残ること」を要件として NG のまま残している。

100MB の転送時間（参考、同一ホスト内）:

| | https | ftp | ftps | sftp |
|---|---|---|---|---|
| upload | 0.7s | 0.7s | 0.7s | 5.7s |
| download | 0.5s | 0.6s | 0.6s | 1.3s |

## 3. 発見事項

| No | 内容 | 対応 |
|---|---|---|
| F1 | RustFS 1.0.7 公式イメージは **FTP / FTPS / WebDAV をネイティブ提供**（既定 feature = ftps + webdav） | ゲートウェイ不要。設計変更 |
| F2 | **SFTP は公式イメージに非搭載**（`rustfs-protocols/sftp` は別 feature） | rclone serve sftp を採用 |
| F3 | FTP/FTPS の認証は S3 アクセスキー/シークレットキー | 平文 FTP は内部限定 |
| F4 | `RUSTFS_FTP(S)_EXTERNAL_IP=""`（空文字）で PASV 全滅 `425 Could not resolve DNS address ''`。curl は EPSV を使うため気付きにくい | 変数を設定しない |
| F5 | FTP/FTPS の `MKD /{bucket}/{dir}` は 257 を返すが **実体なし** | 空フォルダは S3 で作る / SFTP を使う |
| F6 | FTP の `MKD /{bucket}`＝バケット作成、`RMD /{bucket}`＝バケット削除 | 設計どおり |
| F7 | FTP の `DELE` は存在しないキーでも 250 | テストは S3 側で削除を確認 |
| F8 | FTPS ポートへの平文ログインは 534 で拒否 | 期待どおり |
| F9 | rclone `--vfs-cache-mode=writes` は S3 反映が約 5 秒遅延 | `off` に変更 |
| F10 | rclone ディレクトリキャッシュ（既定 5 分）で他プロトコルの変更が見えない | `--dir-cache-time=0s` |
| F11 | Ed25519 ホスト鍵は Apache MINA SSHD（追加ライブラリなし）で鍵交換失敗 | ECDSA P-256 に変更 |
| F12 | RustFS コンテナは uid 10001 で動作。マウントする鍵・証明書は 644 が必要 | gen スクリプトで chmod |
| F13 | ヘルスチェックは `/health/ready`、イメージに curl 同梱 | compose に反映 |
| F14 | AWS SDK v2.60（既定のチェックサム計算有効）で PutObject/GetObject とも問題なし | 追加設定不要 |

## 4. 未検証

- 🔵 外部ホストからの FTP PASV（`EXTERNAL_IP` 設定時の挙動）
- 🔵 最小権限 IAM ユーザでの各プロトコル
- 🔵 FTP の APPE / REST、SFTP のバケット削除
- 🔵 数 GB 級ファイル（マルチパート上限）
