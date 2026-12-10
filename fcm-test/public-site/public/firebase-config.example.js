// 配備時にこのファイルを firebase-config.js として値を埋めて置く（公開して良い値のみ。秘密鍵は書かない）。
// ページ（window）と Service Worker（self）の両方から読み込まれる。
globalThis.FIREBASE_CONFIG = {
  // Firebase Console → プロジェクトの設定 → マイアプリ（ウェブ）
  firebase: {
    apiKey: 'TBD',
    authDomain: 'TBD.firebaseapp.com',
    projectId: 'TBD',
    messagingSenderId: 'TBD',
    appId: 'TBD',
  },
  // Firebase Console → Cloud Messaging → ウェブプッシュ証明書（公開鍵）
  vapidKey: 'TBD',
  // ローカル検証用（本番では null）
  emulators: null, // 例: { auth: 'http://127.0.0.1:9099', firestore: { host: '127.0.0.1', port: 8085 } }
  // E2E テスト専用: FCM に接続せずこのトークンを使う（本番では null）
  testFakeToken: null,
};
