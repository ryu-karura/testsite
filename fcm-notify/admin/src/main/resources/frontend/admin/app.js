const $ = (s) => document.querySelector(s);
const el = (tag, text, cls) => {
  const e = document.createElement(tag);
  if (text !== undefined) e.textContent = text;
  if (cls) e.className = cls;
  return e;
};
const time = (iso) => new Date(iso).toLocaleString('ja-JP', { dateStyle: 'medium', timeStyle: 'short' });
const STATUS = { SENT: '配信済み', MOCK: 'MOCK', FAILED: '失敗', UNKNOWN: '結果不明' };
let state = { topics: [], maxBytes: 1800 };

async function api(url, body) {
  const r = await fetch(url, body === undefined ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
  if (r.status === 401) { location.href = 'login.html'; throw new Error('login'); }
  return { ok: r.ok, data: await r.json().catch(() => ({})) };
}

// ---------- 登録端末数 ----------
const picked = () => document.querySelector('[name=topic]:checked')?.value;
const topic = (id) => state.topics.find((t) => t.id === id);

function renderStatus(s) {
  const first = state.topics.length === 0;
  state = s;
  $('#mock').hidden = !s.mock;
  if (first) {
    $('#targets').replaceChildren(...s.topics.map((t) => {
      const label = el('label');
      const input = el('input');
      Object.assign(input, { type: 'radio', name: 'topic', id: `t-${t.id}`, value: t.id });
      const span = el('span', t.name);
      span.append(el('code', t.id));
      label.append(input, span);
      return label;
    }));
    $('#filter').replaceChildren(new Option('すべて', ''), ...s.topics.map((t) => new Option(t.name, t.id)));
  }
  $('#counts').replaceChildren(...s.topics.map((t) => {
    const li = el('li');
    const name = el('span', t.name);
    name.append(el('code', t.id));
    li.append(name, el('b', `${t.devices.toLocaleString()} 台`));
    return li;
  }));
  $('#total').textContent = s.totalDevices.toLocaleString();
  $('#synced').textContent = s.mock ? 'MOCK のため取り込みません'
    : `最終取り込み: ${s.lastSyncAt ? time(s.lastSyncAt) : 'まだありません'}${s.syncRunning ? '（取り込み中…）' : ''}`;
  $('#sync-error').hidden = !s.syncError;
  $('#sync-error').textContent = s.syncError ? `登録内容を取り込めていません: ${s.syncError}` : '';
}

/** 先に前回の数を出し、裏で取り込んでから更新する。 */
async function refresh() {
  renderStatus((await api('api/status')).data);
  if (state.mock) return;
  $('#synced').textContent += '（取り込み中…）';
  const r = await api('api/sync', {});
  renderStatus(r.ok ? r.data : (await api('api/status')).data);
}

// ---------- 配信 ----------
function result(text, kind) { $('#result').textContent = text; $('#result').className = kind || ''; if (!text) mark(false); }
function mark(on) {
  for (const s of ['#title', '#text']) { $(s).classList.toggle('bad', on); $(s).setAttribute('aria-invalid', on); }
}
const bytes = () => new TextEncoder().encode(JSON.stringify({ title: $('#title').value, body: $('#text').value })).length;

function preview() {
  const t = $('#title').value;
  const b = $('#text').value;
  $('#p-title').textContent = t || (b ? '' : '通知タイトル');
  $('#p-text').textContent = b || (t ? '' : '通知本文');
  const over = bytes() > state.maxBytes;
  $('#size').textContent = over ? '文字が多すぎます。' : `残り 約 ${Math.floor((state.maxBytes - bytes()) / 3)} 文字（日本語の場合）`;
}

$('#form').addEventListener('input', () => { preview(); result(''); });
$('#form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  if (!picked()) return result('配信先の種類を選んでください。', 'ng');
  if ((!$('#title').value.trim() && !$('#text').value.trim()) || bytes() > state.maxBytes) {
    mark(true);
    $('#title').focus();
    return result(bytes() > state.maxBytes ? '文字が多すぎます。短くしてください。' : 'タイトルか本文を入力してください。', 'ng');
  }
  const t = topic(picked());
  $('#c-head').textContent = `「${t.name}」（${t.id}）に配信しますか？`;
  $('#c-devices').textContent = `登録端末数: 約 ${t.devices.toLocaleString()} 台`;
  $('#c-title').textContent = $('#title').value;
  $('#c-text').textContent = $('#text').value;
  $('#confirm').showModal();
});
$('#cancel').onclick = () => $('#confirm').close();

async function send(skipSync) {
  const buttons = document.querySelectorAll('#confirm button, #sync-failed button, #form button');
  buttons.forEach((b) => { b.disabled = true; });
  result('最新の登録内容を取り込んでから配信しています…');
  $('#confirm').close();
  $('#sync-failed').close();
  try {
    const { ok, data } = await api('api/notify', { topic: picked(), title: $('#title').value, body: $('#text').value, skipSync });
    if (!ok && data.code === 'sync_failed') {
      result('');
      const last = state.lastSyncAt ? time(state.lastSyncAt) : null;
      $('#f-detail').textContent = data.error;
      $('#f-effect').textContent = last
        ? `このまま配信すると、${last} より後に登録した人には届かず、停止した人に届くことがあります。`
        : 'まだ一度も取り込めていないため、このまま配信しても届かないことがあります。';
      $('#sync-failed').showModal();
      return;
    }
    if (ok) {
      $('#form').reset();
      preview();
      result(`「${data.topicName}」に配信しました${data.status === 'MOCK' ? '（MOCK）' : ''}。`, 'ok');
    } else {
      result(data.error || '配信できませんでした。', 'ng');
    }
    loadHistory();
    renderStatus((await api('api/status')).data);
  } catch (e) {
    if (e.message !== 'login') result('管理サーバーと通信できませんでした。配信履歴で結果を確かめてください。', 'ng');
  } finally {
    buttons.forEach((b) => { b.disabled = false; });
  }
}
$('#send').onclick = () => send(false);
$('#f-retry').onclick = () => send(false);
$('#f-force').onclick = () => send(true);
$('#f-stop').onclick = () => { $('#sync-failed').close(); result('配信をやめました。'); };

// ---------- 配信履歴 ----------
function historyRow(h) {
  const li = el('li');
  const left = el('div');
  left.append(el('span', h.topicName, 'badge'), el('code', h.topic));
  const mid = el('div');
  mid.append(el('strong', h.title || '（タイトルなし）'), el('div', h.body, 'body'));
  const bad = h.status === 'FAILED' || h.status === 'UNKNOWN';
  if (bad && h.detail) mid.append(el('div', h.detail, 'meta'));
  const right = el('div', `${time(h.at)} / 約 ${h.devices.toLocaleString()} 台 `, 'meta');
  right.append(el('span', STATUS[h.status] || h.status, bad ? 'status bad' : 'status'));
  li.append(left, mid, right);
  li.dataset.id = h.id;
  return li;
}
async function loadHistory(before) {
  const q = new URLSearchParams({ topic: $('#filter').value });
  if (before) q.set('before', before);
  const rows = (await api(`api/history?${q}`)).data;
  if (!before) $('#history').replaceChildren();
  $('#history').append(...rows.map(historyRow));
  if (!before && !rows.length) $('#history').append(el('li', $('#filter').value ? 'この種類の配信はまだありません。' : '配信はまだありません。', 'meta empty'));
  $('#more').hidden = rows.length < 50;
}
$('#filter').onchange = () => loadHistory();
$('#more').onclick = () => loadHistory($('#history').lastElementChild.dataset.id);

// ---------- ログインとパスキー ----------
async function loadAccount() {
  const s = (await api('auth/session')).data;
  const kind = { passkey: 'パスキー', password: 'パスワード', otp: 'ワンタイムパスワード' }[s.kind];
  $('#session-info').textContent = s.kind === 'passkey' ? 'パスキーでログイン中'
    : `${kind}でログイン中（${time(s.expiresAt)} まで）。パスキーを登録すると、次からパスキーで入れます。`;
  $('#passkeys').replaceChildren(...s.passkeys.map((p) => {
    const li = el('li');
    const b = el('button', '削除');
    b.type = 'button';
    b.onclick = async () => {
      if (!confirm(`パスキー「${p.name}」を削除しますか？ このパスキーでのログインも無効になります。`)) return;
      await fetch(`auth/passkeys/${encodeURIComponent(p.id)}`, { method: 'DELETE' });
      loadAccount().catch(() => {});
    };
    li.append(el('span', `${p.name}（登録 ${time(p.createdAt)}、最終使用 ${p.lastUsedAt ? time(p.lastUsedAt) : 'なし'}）`), b);
    return li;
  }));
}
$('#passkey-register').onclick = async () => {
  try {
    const { ok: ready, data: opt } = await api('auth/passkey/register/options', {});
    if (!ready) { alert(opt.error); return; }
    const response = await SimpleWebAuthnBrowser.startRegistration({ optionsJSON: opt.options });
    const { ok, data } = await api('auth/passkey/register/verify', {
      challengeId: opt.challengeId, response, name: $('#passkey-name').value,
    });
    alert(ok ? 'パスキーを登録しました。' : `登録できませんでした: ${data.error}`);
    loadAccount();
  } catch (e) {
    alert(`パスキーの登録を中止しました: ${e.message}`);
  }
};
$('#logout').onclick = async () => { await api('auth/logout', {}); location.href = 'login.html'; };

loadAccount().catch(() => {});
refresh().then(preview).catch(() => {});
loadHistory().catch(() => {});
