// 受信ページ。登録内容は Firestore の registrations/{端末の番号} に保存する。
const SDK = 'https://www.gstatic.com/firebasejs/11.0.2/';
const FIRESTORE = 'https://firestore.googleapis.com/v1/';
const KEY = 'fcm-notify';
const VERIFY_MS = 30 * 24 * 60 * 60 * 1000;

const cfg = self.FCM_NOTIFY_CONFIG;
const $ = (s) => document.querySelector(s);
const el = (tag, text, cls) => {
  const e = document.createElement(tag);
  if (text !== undefined) e.textContent = text;
  if (cls) e.className = cls;
  return e;
};

// ---------- この端末の記録 ----------
// { id: 端末の番号, token: 端末の宛先, topics: 登録しているトピック, verifiedAt: Firestore と一致を確かめた時刻 }
const load = () => { try { return JSON.parse(localStorage.getItem(KEY)) || {}; } catch { return {}; } };
const store = (r) => localStorage.setItem(KEY, JSON.stringify(r));
const newId = () => btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=/g, '');

// ---------- Firestore ----------
const docs = () => `projects/${cfg.firebase.projectId}/databases/(default)/documents`;
const request = async (path, body) => {
  const r = await fetch(`${FIRESTORE}${path}?key=${encodeURIComponent(cfg.firebase.apiKey)}`, body ? {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  } : {});
  if (!r.ok) throw Object.assign(new Error(`firestore-${r.status}`), { status: r.status });
  return r.json();
};

/** 登録内容を保存し、成功したらこの端末にも記録する。書き込みは 1 回。 */
async function save(token, topics) {
  const id = load().id || newId();
  await request(`${docs()}:commit`, {
    writes: [{
      update: {
        name: `${docs()}/registrations/${id}`,
        fields: {
          token: { stringValue: token },
          topics: { arrayValue: { values: topics.map((t) => ({ stringValue: t })) } },
        },
      },
      updateTransforms: [{ fieldPath: 'updatedAt', setToServerValue: 'REQUEST_TIME' }],
    }],
  });
  store({ id, token, topics, verifiedAt: Date.now() });
}

// ---------- FCM ----------
let messaging;
const script = (src) => new Promise((ok, ng) => {
  const s = el('script');
  Object.assign(s, { src, onload: ok, onerror: () => ng(new TypeError('sdk-load')) });
  document.head.append(s);
});
async function sdk() {
  if (messaging) return;
  await script(`${SDK}firebase-app-compat.js`);
  await script(`${SDK}firebase-messaging-compat.js`);
  firebase.initializeApp(cfg.firebase);
  messaging = firebase.messaging();
  // ページを開いている間は自動で表示されないため、ここで表示する
  messaging.onMessage(async (p) => {
    const reg = await navigator.serviceWorker.ready;
    reg.showNotification(p.notification?.title || '', { body: p.notification?.body || '' });
  });
}
async function getToken() {
  await sdk();
  await navigator.serviceWorker.register('firebase-messaging-sw.js');
  return messaging.getToken({ vapidKey: cfg.vapidKey, serviceWorkerRegistration: await navigator.serviceWorker.ready });
}

// ---------- 端末の判定 ----------
const ua = navigator.userAgent;
const isIos = /iPhone|iPad|iPod/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1);
const isAndroid = /Android/.test(ua);
const standalone = navigator.standalone === true || matchMedia('(display-mode: standalone)').matches;
const supported = 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window;
function iosIsOld() {
  const m = ua.match(/Version\/(\d+)\.(\d+)/) || ua.match(/OS (\d+)_(\d+)/);
  return m ? Number(m[1]) < 16 || (Number(m[1]) === 16 && Number(m[2]) < 4) : false;
}

// ---------- 案内 ----------
function show(kind, ...children) {
  $('#message').replaceChildren(...children.map((c) => (typeof c === 'string' ? el('p', c) : c)));
  $('#message').className = `box ${kind}`;
  $('#message').hidden = false;
}
const SVG = {
  share: '<rect x="18" y="26" width="28" height="28" rx="4"/><path d="M32 38V10M22 20l10-10 10 10"/>',
  add: '<rect x="14" y="14" width="36" height="36" rx="7"/><path d="M32 23v18M23 32h18"/>',
  open: '<rect x="14" y="8" width="36" height="36" rx="9"/><path d="M24 31c3-3 3-5 3-8a5 5 0 0 1 10 0c0 3 0 5 3 8zM30 35h4M20 54h24"/>',
};
function steps(list) {
  const ol = el('ol', undefined, 'steps');
  for (const [text, icon] of list) {
    const li = el('li');
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    for (const [k, v] of Object.entries({ viewBox: '0 0 64 64', fill: 'none', stroke: 'currentColor', 'stroke-width': 3, 'aria-hidden': 'true' })) svg.setAttribute(k, v);
    svg.innerHTML = SVG[icon];
    li.append(el('span', text), svg);
    ol.append(li);
  }
  return ol;
}
const unblockSteps = () => {
  if (isIos) return '「設定」→「通知」→ ホーム画面に追加したこのページの名前 →「通知を許可」をオンにしてください。';
  if (isAndroid) return 'アドレスバーの左のマークを押し、「権限」または「サイトの設定」→「通知」を「許可」に変えてください。';
  if (/Firefox\//.test(ua)) return 'アドレスバーの左のマークを押し、「通知の送信」の「ブロック」の横の × を押してください。';
  if (/Macintosh/.test(ua) && !/Chrome|Edg/.test(ua)) return 'メニューの「Safari」→「設定」→「Web サイト」→「通知」で、このサイトを「許可」に変えてください。';
  return 'アドレスバーの左のマークを押し、「通知」を「許可」に変えてください。';
};

function showBlocked() {
  $('#form').hidden = true;
  show('ng', 'このページからの通知がブロックされています。', unblockSteps(), '変えた後で、このページを開き直してください。');
}
function showActive(n) {
  show('ok', `${n}種類の通知を受け取り中です。このページを閉じても届きます。`,
    el('small', '止めたいときは、下のスイッチをオフにして保存してください。'));
}
function showError(e) {
  const code = e.code || e.message || String(e);
  const text = e.status === 429 ? '登録が混み合っています。しばらくしてから、もう一度お試しください。'
    : !navigator.onLine || e instanceof TypeError ? '通信できませんでした。電波のよい場所で、もう一度お試しください。'
      : `保存できませんでした。時間をおいて、もう一度お試しください。${cfg.contact ? '続くときは、下のお問い合わせ先へご連絡ください。' : ''}`;
  show('ng', text, el('small', `（エラーコード: ${code}）`));
}

// ---------- 画面 ----------
let topics = [];
let saved = new Set();
let busy = false;
const boxes = () => [...document.querySelectorAll('#topics input')];
const picked = () => boxes().filter((b) => b.checked).map((b) => b.value);

function render() {
  const n = picked().length;
  const changed = boxes().some((b) => b.checked !== saved.has(b.value));
  boxes().forEach((b) => { b.closest('label').querySelector('.on').hidden = !saved.has(b.value); b.disabled = busy; });
  const first = saved.size === 0;
  $('#save').disabled = busy || !changed;
  $('#save').textContent = busy ? '保存しています…'
    : first ? (n ? `選んだ${n}種類を受け取る` : '種類を選んでください')
      : (n || !changed ? '変更を保存' : 'すべての通知を止める');
  $('#hint').textContent = first && n && Notification.permission !== 'granted'
    ? '押すと、ブラウザが通知を許可するか確認します。「許可」を押してください。'
    : (!first && !changed ? '変更はありません。' : '');
}

async function onSave() {
  const want = picked();
  busy = true;
  render();
  try {
    if (want.length) {
      // iPhone・iPad では、押した直後に許可を求める必要がある。ほかの処理より先に行う
      const permission = await Notification.requestPermission();
      if (permission === 'denied') { showBlocked(); return; }
      if (permission !== 'granted') {
        show('', '通知の許可が選ばれませんでした。もう一度ボタンを押し、「許可」を選んでください。');
        return;
      }
      await save(await getToken(), want);
      showActive(want.length);
    } else {
      await save(load().token, []);
      show('', 'すべての通知を止めました。このページから、いつでも受け取りを再開できます。');
      // 宛先も無効にする。失敗しても、登録内容は停止済み
      sdk().then(() => messaging.deleteToken()).catch(() => {});
    }
    saved = new Set(want);
  } catch (e) {
    showError(e);
  } finally {
    busy = false;
    render();
    $('#message').scrollIntoView({ block: 'center' });
  }
}

/** 登録済みの端末で開いたとき: 宛先が変わっていれば保存し直し、30 日ごとに Firestore に残っているか確かめる。 */
async function repair() {
  const r = load();
  const token = await getToken();
  if (token !== r.token) { await save(token, r.topics); return; }
  if (Date.now() - r.verifiedAt < VERIFY_MS) return;
  try {
    await request(`${docs()}/registrations/${r.id}`);
    store({ ...r, verifiedAt: Date.now() });
  } catch (e) {
    if (e.status !== 404) throw e;
    await save(token, r.topics);
  }
}

async function init() {
  document.title = cfg.siteName;
  $('#site-name').textContent = cfg.siteName;
  $('#desc').textContent = cfg.description;
  $('#contact').hidden = !cfg.contact;
  $('#contact').textContent = `お問い合わせ: ${cfg.contact}`;

  if (!cfg.firebase || !cfg.vapidKey) {
    show('', '現在、通知の受け付けを停止しています。しばらくしてから、もう一度このページを開いてください。');
    return;
  }
  if (isIos && iosIsOld()) {
    show('ng', 'お使いの iPhone・iPad のバージョンでは、通知を受け取れません。iOS / iPadOS 16.4 以上が必要です。',
      'バージョンは「設定」→「一般」→「情報」で確かめられます。「設定」→「一般」→「ソフトウェアアップデート」で更新してから、もう一度開いてください。');
    return;
  }
  if (isIos && !standalone) {
    show('', 'iPhone・iPad では、このページをホーム画面に追加すると、通知を受け取れます。', steps([
      ['共有ボタン（四角から矢印が出ているマーク）を押す。見つからないときは「…」のボタンの中にあります', 'share'],
      ['「ホーム画面に追加」を押し、右上の「追加」を押す', 'add'],
      ['ホーム画面に増えたアイコンから開き直し、受け取る通知を選ぶ', 'open'],
    ]), el('small', '「ホーム画面に追加」がないときは、Safari でこのページを開いてください。'));
    return;
  }
  if (!supported) {
    show('ng', 'お使いのブラウザでは通知を受け取れません。Chrome・Edge・Firefox・Safari のどれかで、このページを開き直してください。',
      'ほかのアプリの中で開いているときは、メニューから「ブラウザで開く」を選んでください。');
    return;
  }

  const r = load();
  if (Notification.permission === 'denied') {
    showBlocked();
    // ブロックした端末は届かないので、登録内容も停止にする（1 回だけ）
    if (r.topics?.length) await save(r.token, []).catch(() => {});
    return;
  }

  topics = await (await fetch('topics.json', { cache: 'no-cache' })).json();
  saved = new Set((r.topics || []).filter((id) => topics.some((t) => t.id === id)));
  $('#topics').replaceChildren(...topics.map((t) => {
    const li = el('li');
    const label = el('label');
    const input = el('input');
    Object.assign(input, { type: 'checkbox', value: t.id, checked: saved.has(t.id) });
    input.addEventListener('change', render);
    const text = el('span');
    text.append(el('strong', t.name));
    if (t.description) text.append(el('small', t.description));
    label.append(input, text, el('span', '受け取り中', 'on'));
    li.append(label);
    return li;
  }));
  const setAll = (v) => () => { boxes().forEach((b) => { b.checked = v; }); render(); };
  $('#all').onclick = setAll(true);
  $('#none').onclick = setAll(false);
  $('#save').onclick = onSave;
  $('#form').hidden = false;
  if (saved.size && Notification.permission !== 'granted') {
    // ブラウザの設定で許可が取り消されている。もう一度押せば許可を求める
    saved = new Set();
    show('', '通知の許可が取り消されています。受け取る種類を確かめて、下のボタンを押してください。');
  } else if (saved.size) {
    showActive(saved.size);
    repair().catch(() => {}); // 失敗しても表示は変えず、次に開いたときにやり直す
  }
  render();
}

init().catch(showError);
