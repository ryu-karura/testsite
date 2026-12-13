// fcm-notify E2E（どのバックエンドでも同じテスト）。Playwright の仮想認証器でパスキーを使う。
// PHASE=1: OTP ログイン → パスキー登録 → ログアウト → パスキーでログイン → 配信
// PHASE=2: （バックエンド再作成後）パスキーセッションが有効 → パスキー削除でセッション無効
import { chromium } from 'playwright';

const B = process.env.BASE_URL || 'http://localhost:8090';
const MAIL = process.env.MAILPIT_URL || 'http://localhost:8025';
const BACKEND = process.env.BACKEND || '?';
const PHASE = process.env.PHASE || '1';
const STATE = '/work/.state.json';
let failed = 0;
const ok = (c, m) => { console.log(`${c ? 'PASS' : 'FAIL'} [${BACKEND}] ${m}`); if (!c) failed++; };

const latestOtp = async () => {
  const r = await (await fetch(`${MAIL}/api/v1/messages`)).json();
  return r.messages[0]?.Subject.match(/(\d{6})$/)?.[1];
};

const browser = await chromium.launch();
const ctx = await browser.newContext(PHASE === '2' ? { storageState: STATE } : {});
const page = await ctx.newPage();
page.on('dialog', (d) => d.accept());
const cdp = await ctx.newCDPSession(page);
await cdp.send('WebAuthn.enable');
await cdp.send('WebAuthn.addVirtualAuthenticator', {
  options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true },
});

if (PHASE === '1') {
  // 未ログイン
  await page.goto(`${B}/`);
  ok(page.url().endsWith('/login.html'), 'unauthenticated / redirects to login');
  ok((await fetch(`${B}/api/history`)).status === 401, 'api 401 without session');
  ok((await fetch(`${B}/app.js`, { redirect: 'manual' })).status === 302, 'admin asset redirects without session');
  ok((await fetch(`${B}/vendor/index.umd.min.js`)).status === 200, 'public vendor asset served');
  for (const p of ['/vendor/..%2f..%2f..%2f..%2fetc%2fpasswd', '/%2e%2e/%2e%2e/%2e%2e/etc/passwd']) {
    const t = await (await fetch(B + p, { redirect: 'manual' })).text();
    ok(!t.includes('root:'), `path traversal blocked (${p})`);
  }
  ok(await page.isHidden('#passkey-section'), 'passkey login hidden when none registered');

  // OTP 再送（起動時送信の 60 秒制限が明けるまで待つ）
  await fetch(`${MAIL}/api/v1/messages`, { method: 'DELETE' });
  for (let i = 0; i < 70; i++) {
    await page.click('#otp-send');
    await page.waitForTimeout(1000);
    if (!(await page.textContent('#msg')).includes('秒後')) break;
  }
  await page.waitForTimeout(1500);
  const code = await latestOtp();
  ok(/^\d{6}$/.test(code || ''), `OTP received by mail (${code})`);
  await page.click('#otp-send');
  await page.waitForTimeout(500);
  ok((await page.textContent('#msg')).includes('秒後'), 'resend rate limited');

  await page.fill('input[name=code]', code === '000000' ? '111111' : '000000');
  await page.click('#otp-form button');
  await page.waitForTimeout(500);
  ok((await page.textContent('#msg')).includes('違います'), 'wrong OTP rejected');

  await page.fill('input[name=code]', code);
  await page.click('#otp-form button');
  await page.waitForURL(`${B}/`);
  await page.waitForSelector('#account:not([hidden])');
  ok((await page.textContent('#session-info')).includes('ワンタイムパスワード'), 'logged in by OTP');
  const otpCookie = (await ctx.cookies()).find((c) => c.name === 'sid');
  const otpMin = (otpCookie.expires * 1000 - Date.now()) / 60000;
  ok(otpMin > 14 && otpMin <= 15.1, `OTP session ~15 min (${otpMin.toFixed(1)})`);
  ok(otpCookie.httpOnly && otpCookie.sameSite === 'Strict', 'cookie HttpOnly + SameSite=Strict');
  const reuse = await fetch(`${B}/auth/otp/verify`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ code }) });
  ok(reuse.status === 401, 'OTP cannot be reused');

  // ステータス・配信
  await page.waitForFunction(() => document.querySelector('#status').textContent.includes('バックエンド'));
  ok((await page.textContent('#status')).includes(`バックエンド: ${BACKEND}`), 'status shows backend name');
  await page.click('#notify-form button');
  await page.waitForTimeout(800);
  ok((await page.textContent('#result')).includes('エラー'), 'empty notify rejected');
  await page.fill('input[name=title]', 'メンテナンスのお知らせ');
  await page.fill('textarea[name=body]', '明日 10:00〜11:00 は停止します');
  await page.click('#notify-form button');
  await page.waitForFunction(() => document.querySelector('#result').textContent.includes('配信しました'));
  await page.waitForTimeout(500);
  ok((await page.textContent('#history')).includes('メンテナンスのお知らせ'), 'notify appears in history');

  // パスキー登録 → 永続セッション
  await page.fill('#passkey-name', 'test-key');
  await page.click('#passkey-register');
  await page.waitForFunction(() => document.querySelector('#session-info').textContent.includes('パスキーでログイン'), null, { timeout: 15000 });
  ok((await page.textContent('#passkeys')).includes('test-key'), 'passkey registered');
  const pkCookie = (await ctx.cookies()).find((c) => c.name === 'sid');
  const pkDays = (pkCookie.expires * 1000 - Date.now()) / 86400000;
  ok(pkDays > 399, `passkey session persistent (${pkDays.toFixed(0)} days)`);

  // ログアウト → パスキーでログイン
  await page.click('#logout');
  await page.waitForURL(/login\.html$/);
  await page.waitForSelector('#passkey-section:not([hidden])');
  await page.click('#passkey-login');
  await page.waitForURL(`${B}/`);
  await page.waitForSelector('#account:not([hidden])');
  ok((await page.textContent('#session-info')).includes('パスキーでログイン中'), 'logged in by passkey');
  await ctx.storageState({ path: STATE });
} else {
  await page.goto(`${B}/`);
  await page.waitForSelector('#account:not([hidden])');
  ok(page.url() === `${B}/`, 'passkey session survives backend recreate');
  const st = await page.evaluate(async () => (await fetch('api/notify', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ body: '本文だけ' }),
  })).status);
  ok(st === 200, 'notify with body only');
  await page.click('#passkeys button');
  await page.waitForTimeout(1000);
  await page.goto(`${B}/`);
  ok(page.url().endsWith('/login.html'), 'deleting passkey invalidates its session');
}

await browser.close();
process.exit(failed ? 1 : 0);
