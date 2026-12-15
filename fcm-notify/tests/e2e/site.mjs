// 受信ページ
import { check, finish, launch, site, docs, db, until, SITE } from './lib.mjs';

const browser = await launch();
const text = (p) => p.locator('#message').innerText();
const rec = (p) => p.evaluate(() => JSON.parse(localStorage.getItem('fcm-notify') || 'null'));
const doc = async (id) => (await db(`/registrations/${id}`, { owner: true })).data.fields;
const topicsOf = (f) => (f.topics.arrayValue.values || []).map((v) => v.stringValue);

// ---------- 登録 → 変更 → 停止 → 再開 ----------
{
  const { page, net, errors } = await site(browser);
  await page.locator('#topics input').first().waitFor();
  check('トピックが 3 つ並ぶ', await page.locator('#topics input').count() === 3);
  check('内部キーを出さない', !(await page.locator('main').innerText()).includes('event_tokyo'));
  check('選ぶまで保存できない', await page.locator('#save').isDisabled());
  check('表示だけでは Firestore に接続しない', net.calls.length === 0, net.calls);
  await page.screenshot({ path: 'shots/site-first.png', fullPage: true });
  await page.locator('#topics label').nth(0).click();
  await page.locator('#topics label').nth(2).click();
  check('ボタンに数が出る', (await page.locator('#save').innerText()).includes('2種類'));
  net.mode = 'quota';
  await page.locator('#save').click();
  await page.getByText('混み合っています').waitFor();
  check('保存できなかったら記録しない', await rec(page) === null);
  net.mode = 'offline';
  await page.locator('#save').click();
  await page.getByText('通信できませんでした').waitFor();
  net.mode = 'ok';
  await page.locator('#save').click();
  await page.getByText('2種類の通知を受け取り中').waitFor();
  await page.screenshot({ path: 'shots/site-active.png', fullPage: true });
  const r = await rec(page);
  check('番号は 43 文字', /^[A-Za-z0-9_-]{43}$/.test(r.id), r);
  let f = await doc(r.id);
  check('Firestore に保存', f.token.stringValue === 'tok-page' && topicsOf(f).join() === 'news,sale' && f.updatedAt, f);

  net.calls.length = 0;
  await page.reload();
  await page.getByText('2種類の通知を受け取り中').waitFor();
  await page.waitForTimeout(800);
  check('開き直しても選択が残り、Firestore に接続しない', await page.locator('#topics input:checked').count() === 2 && net.calls.length === 0, net.calls);

  await page.evaluate(() => localStorage.setItem('__token', 'tok-page2'));
  await page.reload();
  check('宛先が変わったら保存し直す', await until(async () => (await doc(r.id)).token.stringValue === 'tok-page2'));

  await db(`/registrations/${r.id}`, { method: 'DELETE', owner: true });
  await page.evaluate(() => { const v = JSON.parse(localStorage.getItem('fcm-notify')); v.verifiedAt = 0; localStorage.setItem('fcm-notify', JSON.stringify(v)); });
  await page.reload();
  check('30 日ごとの確認で、消えていたら保存し直す', await until(async () => (await doc(r.id))?.token));
  check('確認した時刻を残す', await until(async () => (await rec(page)).verifiedAt > 0));

  await page.evaluate(() => self.__push({ notification: { title: '表示中', body: '本文' } }));
  const shown = await page.evaluate(async () => (await (await navigator.serviceWorker.ready).getNotifications()).map((n) => n.title));
  check('表示中の受信も通知で出す', shown.includes('表示中'), shown);

  await page.locator('#none').click();
  check('停止のボタン', (await page.locator('#save').innerText()) === 'すべての通知を止める');
  await page.locator('#save').click();
  await page.getByText('すべての通知を止めました').waitFor();
  f = await doc(r.id);
  check('停止はトピックなしで保存', topicsOf(f).length === 0);
  check('宛先も無効にする', await until(() => page.evaluate(() => localStorage.getItem('__deleted') === '1')));
  await page.locator('#topics label').nth(1).click();
  await page.locator('#save').click();
  await page.getByText('1種類の通知を受け取り中').waitFor();
  check('再開は同じ番号', topicsOf(await doc(r.id)).join() === 'event_tokyo');

  // 登録した後にブロックされた
  await page.evaluate(() => localStorage.setItem('__perm', 'denied'));
  await page.reload();
  check('ブロックの案内', (await text(page)).includes('ブロックされています'));
  check('ブロックした端末は停止にする', await until(async () => topicsOf(await doc(r.id)).length === 0));
  check('ページのエラーなし', errors.length === 0, errors);
  await db(`/registrations/${r.id}`, { method: 'DELETE', owner: true });
}

// ---------- 許可しなかった ----------
for (const [answer, expected] of [['denied', 'ブロックされています'], ['default', '通知の許可が選ばれませんでした']]) {
  const { ctx, page, net } = await site(browser, { init: `localStorage.setItem('__answer', '${answer}')` });
  await page.locator('#topics label').first().click();
  await page.locator('#save').click();
  await page.getByText(expected).waitFor();
  check(`許可の答え ${answer}: 案内を出し、保存しない`, net.calls.length === 0);
  await ctx.close();
}

// ---------- iPhone・iPad ----------
const iphone = (v) => `Mozilla/5.0 (iPhone; CPU iPhone OS ${v.replace('.', '_')} like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/${v} Mobile/15E148 Safari/604.1`;
async function ios(name, userAgent, init, expected, form) {
  const { ctx, page, errors } = await site(browser, { context: { userAgent }, init });
  await page.locator('#message:visible, #topics label:visible').first().waitFor();
  if (expected) check(`${name}: 案内`, (await text(page)).includes(expected), await text(page));
  await page.waitForTimeout(300);
  check(`${name}: 選択欄${form ? 'あり' : 'なし'}`, await page.locator('#form').isVisible() === form && errors.length === 0, errors);
  await page.screenshot({ path: `shots/site-${name}.png`, fullPage: true });
  await ctx.close();
}
await ios('iPhone-Safari', iphone('17.5'), '', 'ホーム画面に追加', false);
await ios('iPhone-古い', iphone('16.3'), '', '16.4 以上', false);
await ios('iPhone-16.4-追加済み', iphone('16.4'), 'Object.defineProperty(navigator, "standalone", { get: () => true })', null, true);
await ios('iPad', 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15',
  'Object.defineProperty(navigator, "maxTouchPoints", { get: () => 5 })', 'ホーム画面に追加', false);

// ---------- 設定と表示 ----------
{
  const ctx = await browser.newContext({ viewport: { width: 320, height: 700 } });
  await ctx.route('**/config.js', (r) => r.fulfill({ contentType: 'application/javascript',
    body: 'self.FCM_NOTIFY_CONFIG = { firebase: null, vapidKey: "", siteName: "店の通知", description: "説明", contact: "03-0000-0000" };' }));
  const page = await ctx.newPage();
  await page.goto(SITE);
  check('設定がなければ受け付け停止中', (await text(page)).includes('受け付けを停止'));
  check('名前・説明・問い合わせ先', await page.title() === '店の通知' && (await page.locator('body').innerText()).includes('03-0000-0000'));
  check('幅 320 で横にはみ出さない', await page.evaluate(() => document.documentElement.scrollWidth <= 320));
  const manifest = await (await fetch(`${SITE}manifest.webmanifest`)).json();
  check('アイコンがある', (await Promise.all([...manifest.icons.map((i) => i.src), 'icons/icon-180.png'].map((s) => fetch(SITE + s)))).every((r) => r.ok));
  for (const p of ['login.html', 'api/status', 'auth/info']) check(`管理画面の手がかりがない: ${p}`, (await fetch(SITE + p)).status === 404);
}
check('テストの登録が残っていない', (await docs()).length === 0);
await browser.close();
finish();
