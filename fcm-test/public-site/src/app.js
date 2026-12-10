// 利用者向け Web プッシュ購読ページ。自前のバックエンドは持たない。
// 購読状態は Firestore の subscribers/{匿名uid} に保存し、権限は Firestore セキュリティルールで制御する。
import { initializeApp } from 'firebase/app';
import { connectAuthEmulator, getAuth, signInAnonymously } from 'firebase/auth';
import {
  arrayRemove, arrayUnion, connectFirestoreEmulator, deleteDoc, doc, getDoc, getFirestore,
  serverTimestamp, setDoc, updateDoc,
} from 'firebase/firestore/lite';
import { deleteToken, getMessaging, getToken, isSupported, onMessage } from 'firebase/messaging';

const cfg = globalThis.FIREBASE_CONFIG;
const $ = (id) => document.getElementById(id);

const state = {
  uid: null,
  channels: [],     // [{id, name, description}]
  subscribed: null, // Firestore 上のドキュメント（無ければ null）
  pushSupported: false,
  swRegistration: null,
};

let app;
let auth;
let db;
let messaging;

main().catch((e) => showMessage(`初期化に失敗しました: ${e.message}`, true));

async function main() {
  app = initializeApp(cfg.firebase);
  auth = getAuth(app);
  db = getFirestore(app);
  if (cfg.emulators) {
    connectAuthEmulator(auth, cfg.emulators.auth, { disableWarnings: true });
    connectFirestoreEmulator(db, cfg.emulators.firestore.host, cfg.emulators.firestore.port);
  }

  state.pushSupported = 'serviceWorker' in navigator && 'PushManager' in window
    && 'Notification' in window && (await isSupported());
  if (state.pushSupported) {
    // スコープを / にするため Service Worker はルートに置く
    state.swRegistration = await navigator.serviceWorker.register('/firebase-messaging-sw.js');
    messaging = getMessaging(app);
    onMessage(messaging, onForegroundMessage);
  }

  // 匿名認証: ブラウザごとに uid が発行され、IndexedDB に保持される
  const cred = await signInAnonymously(auth);
  state.uid = cred.user.uid;

  await Promise.all([loadChannels(), loadMySubscription()]);
  await refreshTokenIfChanged();
  bindEvents();
  render();
}

async function loadChannels() {
  const snap = await getDoc(doc(db, 'config', 'channels'));
  state.channels = snap.exists() ? (snap.data().items ?? []) : [];
}

/** 「購読中か」はサーバ（Firestore）の状態を正とする。 */
async function loadMySubscription() {
  const snap = await getDoc(myRef());
  state.subscribed = snap.exists() ? snap.data() : null;
}

function myRef() {
  return doc(db, 'subscribers', state.uid);
}

async function obtainToken() {
  if (cfg.testFakeToken) {
    return cfg.testFakeToken;
  }
  return getToken(messaging, { vapidKey: cfg.vapidKey, serviceWorkerRegistration: state.swRegistration });
}

/** トークンはブラウザ側で変わることがあるため、表示のたびに確認して差し替える。 */
async function refreshTokenIfChanged() {
  if (!state.subscribed || !state.pushSupported || Notification.permission !== 'granted') {
    return;
  }
  const token = await obtainToken();
  if (token && token !== state.subscribed.token) {
    await updateDoc(myRef(), { token, updatedAt: serverTimestamp() });
    await loadMySubscription();
  }
}

async function subscribe(channelId) {
  if (Notification.permission === 'default') {
    await Notification.requestPermission();
  }
  if (Notification.permission !== 'granted') {
    render();
    showMessage('通知が許可されていないため登録できません。', true);
    return;
  }
  const token = await obtainToken();
  if (state.subscribed) {
    await updateDoc(myRef(), { token, channels: arrayUnion(channelId), updatedAt: serverTimestamp() });
  } else {
    await setDoc(myRef(), {
      token,
      channels: [channelId],
      userAgent: navigator.userAgent.slice(0, 512),
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  }
  await loadMySubscription();
  showMessage(`「${channelName(channelId)}」を登録しました。`);
}

async function unsubscribe(channelId) {
  await updateDoc(myRef(), { channels: arrayRemove(channelId), updatedAt: serverTimestamp() });
  await loadMySubscription();
  showMessage(`「${channelName(channelId)}」を解除しました。`);
}

async function unsubscribeAll() {
  await deleteDoc(myRef());
  if (state.pushSupported && !cfg.testFakeToken && Notification.permission === 'granted') {
    await deleteToken(messaging).catch(() => {});
  }
  state.subscribed = null;
  showMessage('すべての購読を解除しました。');
}

function onForegroundMessage(payload) {
  const title = payload.notification?.title ?? payload.data?.title ?? '(無題)';
  $('last-received').textContent = `${new Date().toLocaleString()}「${title}」`;
  // 前面表示中は自動で通知が出ないため、自前で表示する
  state.swRegistration?.showNotification(title, { body: payload.notification?.body ?? payload.data?.body ?? '' });
}

function bindEvents() {
  $('channels').addEventListener('click', (ev) => {
    const btn = ev.target.closest('button[data-channel]');
    if (!btn) return;
    const id = btn.dataset.channel;
    const action = btn.dataset.action === 'unsubscribe' ? unsubscribe : subscribe;
    runExclusive(() => action(id));
  });
  $('unsubscribe-all').addEventListener('click', () => runExclusive(unsubscribeAll));
  $('request-permission').addEventListener('click', () => runExclusive(async () => {
    await Notification.requestPermission();
  }));
}

/** 二重押下防止: 処理中は全ボタンを無効化する。 */
async function runExclusive(fn) {
  document.querySelectorAll('button').forEach((b) => { b.disabled = true; });
  try {
    await fn();
  } catch (e) {
    showMessage(`エラー: ${e.message}`, true);
  } finally {
    render();
  }
}

function render() {
  const perm = state.pushSupported ? Notification.permission : 'unsupported';
  $('permission').textContent = {
    granted: '許可済み',
    default: '未許可（登録時に確認します）',
    denied: 'ブロック中（ブラウザの設定から許可してください）',
    unsupported: 'このブラウザは Web プッシュに対応していません',
  }[perm];
  $('permission').dataset.state = perm;
  $('request-permission').hidden = perm !== 'default';
  $('request-permission').disabled = false;

  const sub = state.subscribed;
  $('device').textContent = sub
    ? `登録済み（トークン ${mask(sub.token)}）`
    : '未登録';

  const canSubscribe = perm === 'granted' || perm === 'default';
  const mine = new Set(sub?.channels ?? []);
  const tbody = $('channels').querySelector('tbody');
  tbody.replaceChildren(...state.channels.map((ch) => {
    const on = mine.has(ch.id);
    const tr = document.createElement('tr');
    tr.id = `ch-${ch.id}`;
    tr.innerHTML = `
      <td><span class="name"></span><small class="desc"></small></td>
      <td class="state ${on ? 'on' : 'off'}">${on ? '● 購読中' : '○ 未購読'}</td>
      <td><button type="button" data-channel="${ch.id}" data-action="${on ? 'unsubscribe' : 'subscribe'}">${on ? '解除' : '登録'}</button></td>`;
    tr.querySelector('.name').textContent = ch.name;
    tr.querySelector('.desc').textContent = ch.description ?? '';
    tr.querySelector('button').disabled = !on && !canSubscribe;
    return tr;
  }));
  if (state.channels.length === 0) {
    tbody.innerHTML = '<tr><td colspan="3">チャネルがありません</td></tr>';
  }
  $('unsubscribe-all').disabled = !sub;
}

function channelName(id) {
  return state.channels.find((c) => c.id === id)?.name ?? id;
}

function mask(token) {
  return token && token.length > 12 ? `${token.slice(0, 6)}…${token.slice(-4)}` : '****';
}

function showMessage(text, isError = false) {
  const el = $('message');
  el.textContent = text;
  el.classList.toggle('error', isError);
}
