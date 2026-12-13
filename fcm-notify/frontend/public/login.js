const $ = (s) => document.querySelector(s);
const msg = (t) => { $('#msg').textContent = t; };
const post = (url, body) => fetch(url, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}),
}).then(async (r) => ({ ok: r.ok, data: await r.json().catch(() => ({})) }));

async function init() {
  const info = await (await fetch('auth/info')).json();
  if (info.mode !== 'otp-passkey') { location.href = './'; return; }
  if (info.loggedIn) { location.href = './'; return; }
  $('#otp-info').textContent = info.mailEnabled
    ? `ワンタイムパスワードは ${info.mailTo} に送信されます。`
    : 'メール送信が未設定のため、ワンタイムパスワードはコンテナのログに出力されます（docker compose logs app）。';
  $('#passkey-section').hidden = !(info.hasPasskeys && window.PublicKeyCredential);
}

$('#otp-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const { ok, data } = await post('auth/otp/verify', { code: new FormData(ev.target).get('code') });
  if (ok) location.href = './'; else msg(data.error);
});

$('#otp-send').addEventListener('click', async () => {
  const { ok, data } = await post('auth/otp/send');
  msg(ok ? (data.sent ? '送信しました。メールを確認してください。' : 'コンテナのログに出力しました（メール未設定）。') : data.error);
});

$('#passkey-login').addEventListener('click', async () => {
  try {
    const { data: opt } = await post('auth/passkey/login/options');
    const response = await SimpleWebAuthnBrowser.startAuthentication({ optionsJSON: opt.options });
    const { ok, data } = await post('auth/passkey/login/verify', { challengeId: opt.challengeId, response });
    if (ok) location.href = './'; else msg(data.error);
  } catch (e) {
    msg(`パスキー認証を中止しました: ${e.message}`);
  }
});

init();
