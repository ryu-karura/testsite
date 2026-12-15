import { chromium } from 'playwright';

export const SITE = 'http://localhost:18090/';
export const ADMIN = 'http://localhost:18091/';
const FAKE = 'http://localhost:18099';
const DB = 'http://localhost:18080/v1/projects/demo-test/databases/(default)/documents';

let fails = 0;
export function check(name, ok, detail = '') {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${ok ? '' : ` ${typeof detail === 'string' ? detail : JSON.stringify(detail)}`}`);
  if (!ok) fails += 1;
}
export const finish = () => { console.log(fails ? `${fails} FAILED` : 'OK'); process.exit(fails ? 1 : 0); };
export async function until(f, ms = 15000) {
  const end = Date.now() + ms;
  for (;;) {
    const v = await f();
    if (v || Date.now() > end) return v;
    await new Promise((r) => setTimeout(r, 200));
  }
}

// ---------- 偽の Google ----------
export const fake = async () => (await fetch(`${FAKE}/state`)).json();
export const ctl = (body) => fetch(`${FAKE}/ctl`, { method: 'POST', body: JSON.stringify(body) });

// ---------- Firestore エミュレータ ----------
export const ID = (n) => String(n).padStart(43, 'x');
/** owner: true でルールの対象外（サービスアカウント鍵と同じ） */
export async function db(path, { method = 'GET', body, owner = false } = {}) {
  const r = await fetch(`${DB}${path}`, {
    method, headers: { 'Content-Type': 'application/json', ...(owner ? { Authorization: 'Bearer owner' } : {}) },
    body: body && JSON.stringify(body),
  });
  return { status: r.status, data: await r.json().catch(() => ({})) };
}
export const commit = (id, fields, { transform = true, coll = 'registrations' } = {}) => db(':commit', {
  method: 'POST',
  body: { writes: [{
    update: { name: `projects/demo-test/databases/(default)/documents/${coll}/${id}`, fields },
    ...(transform ? { updateTransforms: [{ fieldPath: 'updatedAt', setToServerValue: 'REQUEST_TIME' }] } : {}),
  }] },
});
export const fields = (token, topics) => ({
  token: { stringValue: token }, topics: { arrayValue: { values: topics.map((t) => ({ stringValue: t })) } },
});
export const register = (n, token, topics) => commit(ID(n), fields(token, topics));
export const docs = async () => (await db('/registrations?pageSize=300', { owner: true })).data.documents || [];

// ---------- ブラウザ ----------
// 通常の headless は通知を出せないため、新しい headless を使う
export const launch = () => chromium.launch({ channel: 'chromium' });
/** Firebase の配信元と Firestore の接続先を、テスト用に置き換えたページを開く */
export async function site(browser, opts = {}) {
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, ...opts.context });
  await ctx.route('https://www.gstatic.com/**', (r) => r.fulfill({
    contentType: 'application/javascript',
    body: `self.firebase = { initializeApp() {}, messaging: () => (self.__m ||= {
      onMessage(f) { self.__push = f; },
      getToken: async () => localStorage.getItem('__token') || 'tok-page',
      deleteToken: async () => localStorage.setItem('__deleted', '1') }) };`,
  }));
  const net = { mode: 'ok', calls: [] };
  await ctx.route('https://firestore.googleapis.com/**', async (r) => {
    const q = r.request();
    net.calls.push(q.method());
    if (net.mode === 'offline') return r.abort();
    if (net.mode === 'quota') return r.fulfill({ status: 429, body: '{}' });
    const res = await fetch(q.url().replace('https://firestore.googleapis.com', 'http://localhost:18080'),
      { method: q.method(), headers: { 'Content-Type': 'application/json' }, body: q.postData() || undefined });
    return r.fulfill({ status: res.status, contentType: 'application/json', headers: { 'Access-Control-Allow-Origin': '*' }, body: await res.text() });
  });
  await ctx.addInitScript(() => {
    let state = localStorage.getItem('__perm') || 'default';
    Object.defineProperty(Notification, 'permission', { get: () => state });
    Notification.requestPermission = async () => {
      state = localStorage.getItem('__answer') || 'granted';
      localStorage.setItem('__perm', state);
      return state;
    };
  });
  await ctx.grantPermissions(['notifications'], { origin: new URL(SITE).origin });
  if (opts.init) await ctx.addInitScript(opts.init);
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(SITE);
  return { ctx, page, net, errors };
}
