// 管理画面と、取り込み・反映・配信。PHASE=1 は最初の起動、PHASE=2 は再起動後
import fs from 'node:fs';
import { check, finish, launch, until, fake, ctl, register, commit, fields, docs, ID, ADMIN } from './lib.mjs';

const phase = process.env.PHASE;
const STATE = '.state.json';
const browser = await launch();
const ctx = await browser.newContext({ viewport: { width: 1100, height: 900 } });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => { if (/Content Security Policy/.test(m.text())) errors.push(m.text()); });
page.on('dialog', (d) => d.accept());
const cdp = await ctx.newCDPSession(page);
await cdp.send('WebAuthn.enable');
const { authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', { options: {
  protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true } });
const api = (path, opt) => ctx.request.fetch(ADMIN + path, opt).then(async (r) => ({ status: r.status(), data: await r.json().catch(() => ({})) }));
const status = async () => (await api('api/status')).data;
const devices = async (id) => (await status()).topics.find((t) => t.id === id).devices;
const syncNow = () => api('api/sync', { method: 'POST' });

async function send(topic, title, body) {
  await page.locator(`label:has(#t-${topic})`).click();
  await page.locator('#title').fill(title);
  await page.locator('#text').fill(body);
  await page.locator('#form button.main').click();
  await page.locator('#confirm').waitFor();
}

if (phase === '1') {
  // ---------- ログイン前 ----------
  for (const p of ['api/status', 'api/history', 'auth/session']) check(`ログイン前は使えない: ${p}`, (await api(p)).status === 401);
  check('ログイン前は配信できない', (await api('api/notify', { method: 'POST', data: { topic: 'news', title: 'x' } })).status === 401);
  await page.goto(ADMIN);
  check('ログイン画面に移る', page.url().endsWith('/login.html'));
  await page.locator('#otp-section').waitFor();
  check('パスワード欄は出ない', !(await page.locator('#password-section').isVisible()));
  await page.locator('#code').fill('000000');
  await page.locator('#otp-form .main').click();
  check('違うワンタイムパスワードは拒否', await until(async () => (await page.locator('#msg').innerText()).length > 0));
  await page.locator('#otp-issue').click();
  await page.getByText('秒後に発行できます').waitFor();
  check('起動時に発行済みなら、続けて発行しない', true);
  await page.screenshot({ path: 'shots/admin-login.png' });
  // ログは外（run.sh）が、共有のファイルに書き出している
  const code = await until(() => fs.readFileSync('.log', 'utf8').match(/ワンタイムパスワード: (\d{6})/)?.[1]);
  await page.locator('#code').fill(code || '');
  await page.locator('#otp-form .main').click();
  await page.locator('#targets label').first().waitFor();
  check('ワンタイムパスワードでログイン', true);

  // ---------- パスキー ----------
  await page.locator('#passkey-name').fill('テスト端末');
  await page.locator('#passkey-register').click();
  await page.locator('#passkeys li').waitFor();
  await page.locator('#logout').click();
  await page.locator('#passkey-section').waitFor();
  check('パスキーをなくしたときのために、ワンタイムパスワードも残る', await page.locator('#otp-section').isVisible());
  check('使ったワンタイムパスワードは無効', (await api('auth/otp/verify', { method: 'POST', data: { code } })).status === 401);
  await page.locator('#passkey-login').click();
  await page.locator('#targets label').first().waitFor();
  check('パスキーでログイン', (await page.locator('#session-info').innerText()).includes('パスキーでログイン中'));

  // ---------- 取り込みと反映 ----------
  check('トピックと内部キー', (await page.locator('#targets').innerText()).includes('event_tokyo'));
  for (let i = 1; i <= 5; i += 1) await register(`a${i}`, `tok-a${i}`, i % 2 ? ['news', 'sale'] : ['news']);
  await register('bad', 'malformed', ['news']);
  await register('oth', 'other-1', ['news']);
  await register('unk', 'tok-unk', ['nosuch']);
  await commit(ID('int'), { ...fields('tok-int', []), topics: { arrayValue: { values: [{ integerValue: 1 }] } } });
  await page.reload();
  check('表示すると取り込まれる', await until(async () => await page.locator('#counts li').first().locator('b').innerText() === '5 台'));
  check('数: 使えない宛先は数えない', await devices('news') === 5 && await devices('sale') === 3, await status());
  let f = await fake();
  check('FCM のトピックに反映', f.topics.news.length === 5 && f.topics.sale.length === 3 && !f.topics.nosuch, f.topics);
  // 取り込みは 10 秒重ねて読むため、その時間が過ぎてから比べる
  await page.waitForTimeout(11000);
  await syncNow();
  const before = (await fake()).calls;
  await syncNow();
  check('変更がなければ FCM を呼ばない', (await fake()).calls === before, (await fake()).calls - before);

  // ---------- 配信 ----------
  await register('late', 'tok-late', ['news']); // 取り込む前に配信する
  await page.locator('#form button.main').click();
  check('選ばないと進めない', (await page.locator('#result').innerText()).includes('種類を選んで'));
  await send('news', '臨時休業', '明日は休みです');
  check('確認に台数と内部キー', /news/.test(await page.locator('#c-head').innerText()) && /5 台/.test(await page.locator('#c-devices').innerText()));
  await page.screenshot({ path: 'shots/admin-confirm.png' });
  await page.locator('#send').click();
  await page.locator('#result.ok').waitFor();
  f = await fake();
  check('1 回の送信で、直前の登録にも届く', f.sent.length === 1 && f.sent[0].to.length === 6 && f.sent[0].to.includes('tok-late'), f.sent);
  check('通知の中身', f.sent[0].notification.title === '臨時休業' && f.sent[0].notification.body === '明日は休みです');
  check('履歴', /配信済み/.test(await page.locator('#history').innerText()) && /約 6 台/.test(await page.locator('#history').innerText()));
  await page.screenshot({ path: 'shots/admin-main.png', fullPage: true });

  // ---------- 変更・停止・無効 ----------
  await register('a1', 'tok-a1', ['sale']); // 変更
  await register('a2', 'tok-a2', []); // 停止
  await register('a3', 'tok-a3new', ['news']); // 宛先が変わった
  await register('a4b', 'tok-a4', ['sale']); // 同じ端末が別の番号で登録し直した
  await ctl({ gone: 'tok-a5' });
  await register('a5', 'tok-a5', ['news', 'event_tokyo']); // 無効になった宛先
  await syncNow();
  f = await fake();
  check('変更・停止・宛先変更を反映', f.topics.news.sort().join() === 'tok-a3new,tok-late' && f.topics.sale.sort().join() === 'tok-a1,tok-a4', f.topics);
  check('数も変わる', await devices('news') === 2 && await devices('sale') === 2 && (await status()).totalDevices === 5, await status());
  const names = async () => (await docs()).map((d) => d.name.split('/').pop());
  check('無効・古い番号の登録内容を Firestore から消す', await until(async () => {
    const n = await names();
    return !n.includes(ID('a5')) && !n.includes(ID('a4'));
  }, 80000), await names());
  check('停止した登録内容はしばらく残す', (await names()).includes(ID('a2')));

  // ---------- 取り込めないとき ----------
  await page.reload();
  await page.waitForTimeout(1000);
  await register('n1', 'tok-n1', ['news']);
  await ctl({ fail: { path: 'topicSubscriptions', status: 503, code: 'UNAVAILABLE' } });
  await send('news', '失敗中', '');
  await page.locator('#send').click();
  await page.locator('#sync-failed').waitFor();
  check('取り込めないと配信しない', (await fake()).sent.length === 1);
  await page.screenshot({ path: 'shots/admin-sync-failed.png' });
  await page.locator('#f-force').click();
  await page.locator('#result.ok').waitFor();
  check('このまま配信する', (await fake()).sent.length === 2);
  await page.reload();
  check('画面に取り込みの失敗を出す', await until(() => page.locator('#sync-error').isVisible()));
  await ctl({ fail: { path: 'messages:send', status: 503, code: 'UNAVAILABLE' } });
  await syncNow();
  await send('sale', '送れない', '');
  await page.locator('#send').click();
  await page.locator('#result.ng').waitFor();
  check('配信の失敗を履歴に残す', await until(async () => /失敗/.test(await page.locator('#history li').first().innerText())));
  await ctl({ fail: null });
  await page.locator('#filter').selectOption('sale');
  check('履歴の絞り込み', await until(async () => await page.locator('#history li').count() === 1));

  // ---------- 入力の確認 ----------
  const post = (data) => api('api/notify', { method: 'POST', data });
  check('空の配信は拒否', (await post({ topic: 'news' })).status === 400);
  check('知らないトピックは拒否', (await post({ topic: 'nosuch', title: 'x' })).status === 400);
  check('長すぎる本文は拒否', (await post({ topic: 'news', title: 'x', body: 'あ'.repeat(700) })).status === 400);
  await page.locator('#text').fill('あ'.repeat(700));
  check('長すぎると画面に出る', (await page.locator('#size').innerText()).includes('多すぎ'));
  await page.setViewportSize({ width: 360, height: 800 });
  check('幅 360 で横にはみ出さない', await page.evaluate(() => document.documentElement.scrollWidth <= 360), await page.evaluate(() => document.documentElement.scrollWidth));
  await page.screenshot({ path: 'shots/admin-narrow.png', fullPage: true });

  // ---------- たくさんの登録 ----------
  const t0 = Date.now();
  for (let i = 0; i < 2300; i += 100) await Promise.all(Array.from({ length: 100 }, (_, j) => register(`m${i + j}`, `tok-m${i + j}`, ['event_tokyo'])));
  await syncNow();
  check('1,000 件を超える取り込み', await devices('event_tokyo') === 2300 && (await fake()).topics.event_tokyo.length === 2300, await devices('event_tokyo'));
  console.log(`  2,300 件の登録と取り込み: ${Date.now() - t0} ms`);

  const { credentials } = await cdp.send('WebAuthn.getCredentials', { authenticatorId });
  fs.writeFileSync(STATE, JSON.stringify({ credentials, cookies: await ctx.cookies() }));
} else {
  const saved = JSON.parse(fs.readFileSync(STATE, 'utf8'));
  await ctx.addCookies(saved.cookies);
  for (const c of saved.credentials) await cdp.send('WebAuthn.addCredential', { authenticatorId, credential: { ...c, signCount: c.signCount + 10 } });
  await page.goto(ADMIN);
  await page.locator('#passkeys li').waitFor();
  check('再起動してもログインしたまま', true);
  check('登録内容と履歴が残る', await devices('event_tokyo') === 2300 && (await page.locator('#history li').count()) === 3, await status());
  check('再起動後も取り込める', (await syncNow()).status === 200);
  await page.locator('#passkeys button').click();
  await until(async () => page.url().endsWith('/login.html') || (await api('auth/session')).status === 401);
  check('パスキーを消すと、そのログインも無効', (await api('auth/session')).status === 401);
}
check('ページのエラーなし', errors.length === 0, errors);
await browser.close();
finish();
