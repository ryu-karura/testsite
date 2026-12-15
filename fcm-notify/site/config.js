// 受信ページの設定。公開してよい値だけを書く（サービスアカウント鍵は書かない）。
// Service Worker からも読み込むため、self に入れる。
self.FCM_NOTIFY_CONFIG = {
  // Web アプリ設定（Firebase コンソールの firebaseConfig）。null の間は「受け付け停止中」と表示する。
  // 例: { apiKey: "...", projectId: "...", messagingSenderId: "...", appId: "..." }
  firebase: null,
  // VAPID 鍵（ウェブプッシュ証明書の「鍵ペア」に表示される文字列）
  vapidKey: "",

  // 受信ページに表示する文字。description と contact は空なら表示しない。
  siteName: "お知らせ通知",
  description: "",
  contact: "",
};
