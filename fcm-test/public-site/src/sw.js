// Firebase Cloud Messaging 用 Service Worker（/firebase-messaging-sw.js として配信）。
import { initializeApp } from 'firebase/app';
import { getMessaging, onBackgroundMessage } from 'firebase/messaging/sw';

self.importScripts('/firebase-config.js');
const cfg = self.FIREBASE_CONFIG;

const messaging = getMessaging(initializeApp(cfg.firebase));

// notification ペイロード付きのメッセージは SDK が自動で表示する。
// data のみのメッセージ（title/body/url を data に入れたもの）はここで表示する。
onBackgroundMessage(messaging, (payload) => {
  if (payload.notification || !payload.data?.title) {
    return;
  }
  self.registration.showNotification(payload.data.title, {
    body: payload.data.body ?? '',
    data: { url: payload.data.url ?? '/' },
  });
});

self.addEventListener('notificationclick', (event) => {
  const url = event.notification.data?.url;
  if (!url) {
    return;
  }
  event.notification.close();
  event.waitUntil(self.clients.openWindow(url));
});
