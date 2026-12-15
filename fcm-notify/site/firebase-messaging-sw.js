// 通知の受信。受信ページを閉じていても動く。
// 通知を押したら受信ページを開く（Firebase の処理より先に登録する必要がある）
self.addEventListener('notificationclick', (ev) => {
  ev.notification.close();
  ev.waitUntil((async () => {
    const pages = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const page = pages.find((c) => c.url.startsWith(self.registration.scope));
    return page ? page.focus() : self.clients.openWindow(self.registration.scope);
  })());
});

importScripts('config.js');
importScripts('https://www.gstatic.com/firebasejs/11.0.2/firebase-app-compat.js');
importScripts('https://www.gstatic.com/firebasejs/11.0.2/firebase-messaging-compat.js');
if (self.FCM_NOTIFY_CONFIG.firebase) {
  firebase.initializeApp(self.FCM_NOTIFY_CONFIG.firebase);
  firebase.messaging();
}
