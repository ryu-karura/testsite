// 静的サイトの E2E テスト（npm run test:e2e）。
// Auth / Firestore はエミュレータ、FCM トークンだけ偽装（testFakeToken）。実際のプッシュ受信は対象外。
// 前提: Playwright と Chromium がインストール済み（npm i -D playwright && npx playwright install chromium）
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { readFileSync } from 'node:fs';
import { extname, join, normalize } from 'node:path';
import { createRequire } from 'node:module';
import { initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteDoc, doc, getDoc, setDoc } from 'firebase/firestore';

const { chromium } = createRequire(import.meta.url)('playwright');

const TEST_CONFIG = `globalThis.FIREBASE_CONFIG = {
  firebase: { apiKey: 'fake-api-key', authDomain: 'demo-fcm-test.firebaseapp.com', projectId: 'demo-fcm-test',
              messagingSenderId: '000000000000', appId: '1:000000000000:web:0000000000000000' },
  vapidKey: 'unused-in-test',
  emulators: { auth: 'http://127.0.0.1:9099', firestore: { host: '127.0.0.1', port: 8085 } },
  // ブラウザ（コンテキスト）ごとに固定の偽トークン。Service Worker 内では localStorage が無いので null
  testFakeToken: typeof localStorage === 'undefined' ? null
    : (localStorage.fakeToken ??= 'fake-token-' + crypto.randomUUID()),
};`;

const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.map': 'application/json' };
let server;
let baseUrl;
let browser;
let env;

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-fcm-test',
    firestore: { rules: readFileSync('../firebase/firestore.rules', 'utf8') },
  });
  await env.clearFirestore();
  await admin((db) => setDoc(doc(db, 'config/channels'), {
    ids: ['news', 'incident', 'campaign'],
    items: [
      { id: 'news', name: 'お知らせ', description: '一般のお知らせ' },
      { id: 'incident', name: '障害情報', description: '障害・メンテナンス' },
      { id: 'campaign', name: 'キャンペーン', description: '' },
    ],
  }));

  server = createServer(async (req, res) => {
    const path = new URL(req.url, 'http://x').pathname;
    if (path === '/firebase-config.js') {
      res.writeHead(200, { 'content-type': 'text/javascript' }).end(TEST_CONFIG);
      return;
    }
    const file = normalize(join('dist', path === '/' ? 'index.html' : path));
    if (!file.startsWith('dist')) {
      res.writeHead(403).end();
      return;
    }
    let body;
    try {
      body = await readFile(file);
    } catch {
      res.writeHead(404).end();
      return;
    }
    res.writeHead(200, { 'content-type': TYPES[extname(file)] ?? 'application/octet-stream' }).end(body);
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  baseUrl = `http://localhost:${server.address().port}`;
  // chrome-headless-shell（既定）は Notification.permission が常に denied のため、新ヘッドレスの Chromium を使う
  browser = await chromium.launch({ channel: 'chromium' });
});

after(async () => {
  await browser?.close();
  server?.close();
  await env?.cleanup();
});

/** 管理者相当（ルール無視）で Firestore を操作する。管理サイトの代わり。 */
async function admin(fn) {
  let result;
  await env.withSecurityRulesDisabled(async (ctx) => { result = await fn(ctx.firestore()); });
  return result;
}

async function openPage(context) {
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(baseUrl);
  await page.locator('#ch-news .state').waitFor();
  return { page, errors };
}

const state = (page, ch) => page.locator(`#ch-${ch} .state`).textContent();
const uidOf = (page) => page.evaluate(async () => {
  // firebase auth の永続化（IndexedDB）から uid を取得
  const db = await new Promise((r) => { const q = indexedDB.open('firebaseLocalStorageDb'); q.onsuccess = () => r(q.result); });
  const all = await new Promise((r) => {
    const q = db.transaction('firebaseLocalStorage').objectStore('firebaseLocalStorage').getAll();
    q.onsuccess = () => r(q.result);
  });
  return all.find((x) => x.fbase_key.startsWith('firebase:authUser:')).value.uid;
});
const serverDoc = (uid) => admin(async (db) => {
  const s = await getDoc(doc(db, `subscribers/${uid}`));
  return s.exists() ? s.data() : null;
});

test('購読の登録・状態表示・解除（通知許可あり）', async () => {
  const context = await browser.newContext();
  await context.grantPermissions(['notifications'], { origin: baseUrl });
  const { page, errors } = await openPage(context);

  assert.equal(await page.locator('#permission').getAttribute('data-state'), 'granted');
  assert.equal((await page.locator('#channels tbody tr').count()), 3);
  for (const ch of ['news', 'incident', 'campaign']) {
    assert.match(await state(page, ch), /未購読/);
  }
  assert.equal(await page.locator('#device').textContent(), '未登録');

  // Service Worker がルートスコープで登録されている
  const swScope = await page.evaluate(async () => (await navigator.serviceWorker.getRegistration('/'))?.scope);
  assert.equal(swScope, `${baseUrl}/`);

  // 登録（複数チャネル）
  await page.click('#ch-news button');
  await page.waitForFunction(() => document.querySelector('#ch-news .state').textContent.includes('購読中'));
  await page.click('#ch-incident button');
  await page.waitForFunction(() => document.querySelector('#ch-incident .state').textContent.includes('購読中'));
  assert.match(await state(page, 'campaign'), /未購読/);

  const uid = await uidOf(page);
  const saved = await serverDoc(uid);
  assert.deepEqual(saved.channels, ['news', 'incident']);
  assert.match(saved.token, /^fake-token-/);

  // 再読込しても購読状態が残る（匿名 uid が永続化されている）
  await page.reload();
  await page.locator('#ch-news .state').waitFor();
  await page.waitForFunction(() => document.querySelector('#ch-news .state').textContent.includes('購読中'));
  assert.match(await state(page, 'incident'), /購読中/);
  assert.equal(await uidOf(page), uid);

  // 解除
  await page.click('#ch-news button');
  await page.waitForFunction(() => document.querySelector('#ch-news .state').textContent.includes('未購読'));
  assert.deepEqual((await serverDoc(uid)).channels, ['incident']);

  // すべて解除 → ドキュメント削除
  await page.click('#unsubscribe-all');
  await page.waitForFunction(() => document.querySelector('#ch-incident .state').textContent.includes('未購読'));
  assert.equal(await serverDoc(uid), null);
  assert.deepEqual(errors, []);
  await context.close();
});

test('購読状態はサーバ（Firestore）を正とする: 管理側で削除されたら未購読表示', async () => {
  const context = await browser.newContext();
  await context.grantPermissions(['notifications'], { origin: baseUrl });
  const { page } = await openPage(context);
  await page.click('#ch-campaign button');
  await page.waitForFunction(() => document.querySelector('#ch-campaign .state').textContent.includes('購読中'));
  const uid = await uidOf(page);

  await admin((db) => deleteDoc(doc(db, `subscribers/${uid}`)));
  await page.reload();
  await page.locator('#ch-campaign .state').waitFor();
  assert.match(await state(page, 'campaign'), /未購読/);
  await context.close();
});

test('別のブラウザは別の購読者として扱われる', async () => {
  const c1 = await browser.newContext();
  const c2 = await browser.newContext();
  await c1.grantPermissions(['notifications'], { origin: baseUrl });
  await c2.grantPermissions(['notifications'], { origin: baseUrl });
  const { page: p1 } = await openPage(c1);
  const { page: p2 } = await openPage(c2);
  await p1.click('#ch-news button');
  await p1.waitForFunction(() => document.querySelector('#ch-news .state').textContent.includes('購読中'));
  await p2.reload();
  await p2.locator('#ch-news .state').waitFor();
  assert.match(await state(p2, 'news'), /未購読/);
  assert.notEqual(await uidOf(p1), await uidOf(p2));
  await c1.close();
  await c2.close();
});

test('通知が許可されない場合は登録されない', async () => {
  const context = await browser.newContext(); // 通知権限を付与しない
  const { page } = await openPage(context);
  await page.click('#ch-news button');
  await page.waitForFunction(() => document.querySelector('#message').textContent.length > 0);
  assert.match(await page.locator('#message').textContent(), /許可されていない/);
  assert.match(await state(page, 'news'), /未購読/);
  assert.equal(await serverDoc(await uidOf(page)), null);
  await context.close();
});
