const $ = (s) => document.querySelector(s);

async function loadStatus() {
  const r = await fetch('api/status');
  if (r.status === 401) { location.href = 'login.html'; return; }
  const s = await r.json();
  $('#status').textContent =
    `FCM: ${s.fcmMode === 'MOCK' ? 'MOCK（送信せず履歴のみ）' : '送信有効'} / トピック: ${s.topic} / バケット: ${s.bucket}`;
}

function renderEntry(e) {
  const li = document.createElement('li');
  const expired = e.expiresAt && new Date(e.expiresAt) < new Date();
  li.innerHTML = `
    <div><strong></strong> <span class="badge"></span></div>
    <div class="meta"></div>
    <div class="link"><a target="_blank" rel="noopener">ダウンロードリンク</a> <button type="button">コピー</button></div>`;
  li.querySelector('strong').textContent = e.file ? e.file : e.title;
  li.querySelector('.badge').textContent = e.push.mode;
  const parts = [`${new Date(e.at).toLocaleString()} 配信`];
  if (e.file) {
    parts.push(`${(e.size / 1024).toFixed(1)} KB`, `期限 ${new Date(e.expiresAt).toLocaleString()}${expired ? '（期限切れ）' : ''}`, `「${e.title}」`);
  } else {
    parts.push('添付なし');
    if (e.body) parts.push(`「${e.body}」`);
  }
  li.querySelector('.meta').textContent = parts.join(' / ');
  if (e.link) {
    li.querySelector('a').href = e.link;
    li.querySelector('.link button').onclick = () => navigator.clipboard.writeText(e.link);
  } else {
    li.querySelector('.link').remove();
  }
  return li;
}

async function loadHistory() {
  const list = await (await fetch('api/history')).json();
  $('#history').replaceChildren(...list.map(renderEntry));
}

$('#share-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const fd = new FormData(ev.target);
  fd.append('baseUrl', location.origin);
  $('#result').textContent = '送信中…';
  const res = await fetch('api/share', { method: 'POST', body: fd });
  const data = await res.json();
  $('#result').textContent = res.ok ? `配信しました（${data.push.mode}）` : `エラー: ${data.error}`;
  if (res.ok) ev.target.reset();
  loadHistory();
});

// ---- ログイン状態・パスキー（OTP + パスキー認証モードのみ） ----
const postJson = (url, body) => fetch(url, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}),
}).then(async (r) => ({ ok: r.ok, data: await r.json().catch(() => ({})) }));

async function loadAccount() {
  const r = await fetch('auth/session');
  if (!r.ok) return; // Basic 認証モード
  const s = await r.json();
  $('#account').hidden = false;
  $('#session-info').textContent = s.kind === 'passkey'
    ? `パスキーでログイン中（永続）`
    : `ワンタイムパスワードでログイン中（${new Date(s.expiresAt).toLocaleTimeString()} まで）`;
  $('#passkey-hint').hidden = s.kind === 'passkey';
  $('#passkeys').replaceChildren(...s.passkeys.map((p) => {
    const li = document.createElement('li');
    li.innerHTML = '<span></span> <span class="meta"></span> <button type="button" class="secondary">削除</button>';
    li.children[0].textContent = p.name;
    li.children[1].textContent = `登録 ${new Date(p.createdAt).toLocaleString()} / 最終使用 ${p.lastUsedAt ? new Date(p.lastUsedAt).toLocaleString() : '-'}`;
    li.querySelector('button').onclick = async () => {
      if (!confirm(`パスキー「${p.name}」を削除しますか？（このパスキーのログインも無効になります）`)) return;
      await fetch(`auth/passkeys/${encodeURIComponent(p.id)}`, { method: 'DELETE' });
      location.reload();
    };
    return li;
  }));
}

$('#passkey-register').addEventListener('click', async () => {
  try {
    const { data: opt } = await postJson('auth/passkey/register/options');
    const response = await SimpleWebAuthnBrowser.startRegistration({ optionsJSON: opt.options });
    const { ok, data } = await postJson('auth/passkey/register/verify', {
      challengeId: opt.challengeId, response, name: $('#passkey-name').value,
    });
    alert(ok ? 'パスキーを登録しました。以降はパスキーでログインできます。' : `登録失敗: ${data.error}`);
    loadAccount();
  } catch (e) {
    alert(`パスキー登録を中止しました: ${e.message}`);
  }
});

$('#logout').addEventListener('click', async () => {
  await postJson('auth/logout');
  location.href = 'login.html';
});

loadStatus();
loadHistory();
loadAccount();
