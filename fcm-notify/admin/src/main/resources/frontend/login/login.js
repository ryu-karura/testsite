const $ = (s) => document.querySelector(s);
const msg = (t) => { $('#msg').textContent = t; };
const post = (url, body) => fetch(url, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}),
}).then(async (r) => ({ ok: r.ok, data: await r.json().catch(() => ({})) }));
const enter = ({ ok, data }) => { if (ok) location.href = './'; else msg(data.error || 'ログインできませんでした'); };

async function init() {
  const info = await (await fetch('auth/info')).json();
  if (info.loggedIn) { location.href = './'; return; }
  const where = info.otpDelivery === 'file' ? '管理サーバーのファイル（DATA_DIR の otp.txt）' : '管理サーバーのログ';
  $('#otp-info').textContent = `${where}に出ている 6 桁を入力してください。${info.otpMinutes} 分有効、1 回だけ使えます。出ていないときや期限が切れたときは「発行する」を押してください。`;
  $('#passkey-section').hidden = !(info.hasPasskeys && window.PublicKeyCredential);
  $('#password-section').hidden = info.firstLogin !== 'password';
  $('#otp-section').hidden = info.firstLogin !== 'otp';
}

$('#password-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  enter(await post('auth/password', { password: $('#password').value }));
});

$('#otp-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  enter(await post('auth/otp/verify', { code: $('#code').value }));
});

$('#otp-issue').addEventListener('click', async () => {
  const { ok, data } = await post('auth/otp/issue');
  msg(ok ? '発行しました。' : data.error);
});

$('#passkey-login').addEventListener('click', async () => {
  try {
    const { data: opt } = await post('auth/passkey/login/options');
    const response = await SimpleWebAuthnBrowser.startAuthentication({ optionsJSON: opt.options });
    enter(await post('auth/passkey/login/verify', { challengeId: opt.challengeId, response }));
  } catch (e) {
    msg(`パスキーでのログインを中止しました: ${e.message}`);
  }
});

init();
